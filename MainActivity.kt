package com.focuslock.app

import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.app.admin.DevicePolicyManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.util.Calendar
import java.util.concurrent.Executors

class MainActivity : Activity() {
    // mindful. AMOLED palette
    private val ACC = 0xFF35D69A.toInt()      // emerald accent
    private val CARD = 0xFF101014.toInt()     // cards
    private val CHIP = 0xFF1A1A20.toInt()     // secondary surfaces
    private val LINE = 0xFF292930.toInt()     // borders
    private val TXT = 0xFFF2F2F5.toInt()      // primary text
    private val MUTED = 0xFF92929B.toInt()    // secondary text
    private val WARN = 0xFFE5B567.toInt()
    private val BAD = 0xFFF16D76.toInt()      // danger
    private val DLG = R.style.MindfulDialog
    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    private val dayNames = arrayOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")

    // Four bottom navigation screens: 0 Settings (HOME), 1 Blocking, 2 Focus, 3 About
    private var screen = 0
    private var listTab = 0     // 0 Blocklist, 1 Whitelist
    private lateinit var content: FrameLayout
    private lateinit var nav: LinearLayout

    private val labelCache = HashMap<String, String>()
    private val missingPkgs = HashSet<String>()
    private val iconCache = object : LruCache<String, Drawable>(160) {}
    private val ioPool = Executors.newFixedThreadPool(2)
    private val ui = Handler(Looper.getMainLooper())
    private val REQ_EXPORT = 7101
    private val REQ_IMPORT = 7102

    private val whitelistInfoTitle = "Whitelist"
    private val whitelistInfoMsg =
        "Whitelisted apps stay accessible during Focus Mode alongside essential system apps (phone, messages, keyboard, and launcher). Blocklist always takes priority over Whitelist."

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Store.init(this)
        val rootV = LinearLayout(this)
        rootV.orientation = LinearLayout.VERTICAL
        rootV.setBackgroundColor(Color.BLACK)
        content = FrameLayout(this)
        rootV.addView(content, LinearLayout.LayoutParams(MATCH, 0, 1f))
        nav = LinearLayout(this)
        nav.orientation = LinearLayout.HORIZONTAL
        val navBg = LayerDrawable(arrayOf<Drawable>(ColorDrawable(LINE), ColorDrawable(CARD)))
        navBg.setLayerInset(1, 0, dp(1), 0, 0)
        nav.background = navBg
        nav.setPadding(0, dp(10), 0, dp(10))
        rootV.addView(nav, LinearLayout.LayoutParams(MATCH, WRAP))
        setContentView(rootV)
        screen = 0
    }

    override fun onResume() {
        super.onResume()
        labelCache.clear()
        missingPkgs.clear()
        render()
    }

    override fun onDestroy() {
        ioPool.shutdownNow()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (screen != 0) {
            screen = 0
            render()
        } else {
            super.onBackPressed()
        }
    }

    // ====================== helpers ======================
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun toast(s: String) { Toast.makeText(this, s, Toast.LENGTH_LONG).show() }
    private fun refresh() { content.post { render() } }
    private fun hm(m: Int): String = String.format("%02d:%02d", m / 60, m % 60)

    private fun fmt(ms: Long): String {
        val m = ms.coerceAtLeast(0L) / 60000
        val d = m / 1440
        val h = (m % 1440) / 60
        val mm = m % 60
        return if (d > 0) "${d}d ${h}h ${mm}m" else "${h}h ${mm}m"
    }

    private fun daysText(mask: Int): String {
        if (mask == 127) return "Every day"
        val l = ArrayList<String>()
        for (i in 0..6) if (((mask shr i) and 1) == 1) l.add(dayNames[i])
        return l.joinToString(", ")
    }

    private fun labelOf(pkg: String): String {
        labelCache[pkg]?.let { return it }
        if (missingPkgs.contains(pkg)) return pkg
        return try {
            val l = packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
            labelCache[pkg] = l
            l
        } catch (e: Exception) {
            missingPkgs.add(pkg)
            pkg
        }
    }

    private fun installed(pkg: String): Boolean {
        labelOf(pkg)
        return !missingPkgs.contains(pkg)
    }

    private fun alpha(color: Int, a: Int): Int = (color and 0x00FFFFFF) or (a shl 24)

    private fun ripple(bg: Drawable, r: Int, tint: Int = 0x24FFFFFF): Drawable =
        RippleDrawable(ColorStateList.valueOf(tint), bg, rounded(TXT, r))

    private fun copyDns(label: String, host: String) {
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(label, host))
            toast("DNS copied")
        } catch (e: Exception) {
            toast("Could not copy DNS")
        }
    }

    private fun brandTitle(size: Float): TextView {
        val sp = SpannableString("mindful.")
        sp.setSpan(ForegroundColorSpan(ACC), 7, 8, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val t = tv("", size, TXT, true)
        t.text = sp
        return t
    }

    private fun field(hint: String, pinStyle: Boolean = false): EditText {
        val e = EditText(this)
        e.hint = hint
        e.setTextColor(TXT)
        e.setHintTextColor(0xFF5E5E68.toInt())
        e.textSize = 15f
        e.setPadding(dp(14), dp(12), dp(14), dp(12))
        e.background = rounded(CHIP, 14, LINE)
        e.isSingleLine = true
        if (pinStyle) e.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        return e
    }

    private fun rounded(color: Int, r: Int, stroke: Int = 0): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = dp(r).toFloat()
        if (stroke != 0) g.setStroke(dp(1), stroke)
        return g
    }

    private fun tv(s: String, size: Float = 15f, color: Int = TXT, bold: Boolean = false): TextView {
        val t = TextView(this)
        t.text = s
        t.textSize = size
        t.setTextColor(color)
        if (bold) t.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        if (size <= 14f) t.setLineSpacing(0f, 1.15f)
        return t
    }

    private fun icon(res: Int, sizeDp: Int, tint: Int): ImageView {
        val v = ImageView(this)
        try {
            v.setImageResource(res)
            v.setColorFilter(tint)
        } catch (e: Exception) {
        }
        v.layoutParams = ViewGroup.LayoutParams(dp(sizeDp), dp(sizeDp))
        return v
    }

    private fun gap(h: Int): View {
        val v = View(this)
        v.layoutParams = LinearLayout.LayoutParams(MATCH, dp(h))
        return v
    }

    private fun gapW(w: Int): View {
        val v = View(this)
        v.layoutParams = LinearLayout.LayoutParams(dp(w), 1)
        return v
    }

    private fun divider(c: LinearLayout) {
        val v = View(this)
        v.setBackgroundColor(LINE)
        val lp = LinearLayout.LayoutParams(MATCH, dp(1))
        lp.setMargins(0, dp(12), 0, dp(12))
        c.addView(v, lp)
    }

    private fun scrollCol(): LinearLayout {
        val sv = ScrollView(this)
        sv.isVerticalScrollBarEnabled = false
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(18), dp(20), dp(18), dp(36))
        sv.addView(col)
        content.addView(sv, FrameLayout.LayoutParams(MATCH, MATCH))
        return col
    }

    private fun card(col: LinearLayout): LinearLayout {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.setPadding(dp(18), dp(16), dp(18), dp(16))
        c.background = rounded(CARD, 18, LINE)
        val lp = LinearLayout.LayoutParams(MATCH, WRAP)
        lp.bottomMargin = dp(16)
        col.addView(c, lp)
        return c
    }

    private fun section(col: LinearLayout, title: String, iconRes: Int): LinearLayout {
        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        head.setPadding(dp(12), dp(7), dp(16), dp(7))
        head.background = rounded(CHIP, 14, LINE)
        head.addView(icon(iconRes, 18, ACC))
        val t = tv(title, 14f, TXT, true)
        t.letterSpacing = 0.04f
        t.setPadding(dp(10), 0, 0, 0)
        head.addView(t)
        val lp = LinearLayout.LayoutParams(WRAP, WRAP)
        lp.bottomMargin = dp(8)
        col.addView(head, lp)
        return card(col)
    }

    private fun pill(text: String, color: Int): TextView {
        val t = tv(text, 12f, color, true)
        t.setPadding(dp(12), dp(5), dp(12), dp(5))
        t.background = rounded(alpha(color, 0x1F), 14, alpha(color, 0x66))
        return t
    }

    private fun outlineBtn(label: String, color: Int = ACC, onClick: () -> Unit): TextView {
        val t = tv(label, 14f, color, true)
        t.gravity = Gravity.CENTER
        t.setPadding(dp(18), dp(9), dp(18), dp(9))
        t.background = ripple(rounded(alpha(color, 0x14), 20, alpha(color, 0x70)), 20)
        t.setOnClickListener { onClick() }
        return t
    }

    private fun banner(text: String, color: Int): TextView {
        val t = tv(text, 13f, color)
        t.setPadding(dp(14), dp(11), dp(14), dp(11))
        t.background = rounded(alpha(color, 0x14), 14, alpha(color, 0x55))
        val lp = LinearLayout.LayoutParams(MATCH, WRAP)
        lp.bottomMargin = dp(14)
        t.layoutParams = lp
        return t
    }

    private fun infoDialog(title: String, msg: String) {
        AlertDialog.Builder(this, DLG).setTitle(title).setMessage(msg).setPositiveButton("OK", null).show()
    }

    private fun infoIcon(title: String, msg: String): ImageView {
        val i = icon(R.drawable.ic_info, 32, MUTED)
        i.setPadding(dp(6), dp(6), dp(6), dp(6))
        i.setOnClickListener { infoDialog(title, msg) }
        return i
    }

    private fun toggleRow(c: LinearLayout, label: String, info: String, on: Boolean, f: (Boolean) -> Unit) {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        r.gravity = Gravity.CENTER_VERTICAL
        r.setPadding(0, dp(4), 0, dp(4))
        r.addView(tv(label, 16f), LinearLayout.LayoutParams(0, WRAP, 1f))
        r.addView(infoIcon(label, info))
        r.addView(gapW(12))
        val sw = Switch(this)
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        sw.thumbTintList = ColorStateList(states, intArrayOf(ACC, 0xFF6E6E78.toInt()))
        sw.trackTintList = ColorStateList(states, intArrayOf(alpha(ACC, 0x66), LINE))
        sw.isChecked = on
        sw.setOnCheckedChangeListener { _, v ->
            f(v)
            refresh()
        }
        r.addView(sw)
        c.addView(r)
    }

    private fun fab(label: String, iconRes: Int, onClick: () -> Unit) {
        val f = LinearLayout(this)
        f.orientation = LinearLayout.HORIZONTAL
        f.gravity = Gravity.CENTER_VERTICAL
        if (label.isEmpty()) f.setPadding(dp(16), dp(16), dp(16), dp(16)) else f.setPadding(dp(18), dp(13), dp(20), dp(13))
        f.background = ripple(rounded(ACC, 20), 20, 0x33000000)
        f.elevation = dp(6).toFloat()
        f.addView(icon(iconRes, 22, Color.BLACK))
        if (label.isNotEmpty()) {
            val t = tv(label, 15f, Color.BLACK, true)
            t.setPadding(dp(8), 0, 0, 0)
            f.addView(t)
        }
        f.setOnClickListener { onClick() }
        val lp = FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.END)
        lp.setMargins(0, 0, dp(18), dp(18))
        content.addView(f, lp)
    }

    private fun appIcon(pkg: String, sizeDp: Int): ImageView {
        val v = ImageView(this)
        if (installed(pkg)) {
            bindIcon(v, pkg)
        } else {
            v.setImageResource(R.drawable.ic_block)
            v.setColorFilter(MUTED)
        }
        v.layoutParams = ViewGroup.LayoutParams(dp(sizeDp), dp(sizeDp))
        return v
    }

    private fun bindIcon(iv: ImageView, pkg: String) {
        iv.tag = pkg
        val c = iconCache.get(pkg)
        if (c != null) {
            iv.setImageDrawable(c.constantState?.newDrawable(resources) ?: c)
            return
        }
        iv.setImageDrawable(null)
        try {
            ioPool.execute {
                val d = try {
                    packageManager.getApplicationIcon(pkg)
                } catch (e: Exception) {
                    null
                }
                if (d != null) {
                    iconCache.put(pkg, d)
                    ui.post {
                        if (iv.tag == pkg) iv.setImageDrawable(d.constantState?.newDrawable(resources) ?: d)
                    }
                }
            }
        } catch (e: Exception) {
        }
    }

    private fun report(res: String) {
        when (res) {
            "done" -> toast("Done")
            "queued" -> toast("Will apply after the time delay")
            "exists" -> toast("Already waiting for its time delay")
            "locked" -> toast("Locked. Uninstall protection period is still running")
        }
    }

    private fun safeStart(i: Intent) {
        try {
            startActivity(i)
        } catch (e: Exception) {
            toast("Could not open that screen")
        }
    }

    private fun approveThen(run: (Boolean) -> Unit) {
        if (Store.focusActive()) {
            toast("Focus Mode is running. Changes are locked")
            return
        }
        if (!Store.protectOn() || !Store.hasPin()) {
            run(false)
            return
        }
        val pin = field("Accountability PIN", true)
        val box = LinearLayout(this)
        box.setPadding(dp(24), dp(8), dp(24), 0)
        box.addView(pin, LinearLayout.LayoutParams(MATCH, WRAP))
        AlertDialog.Builder(this, DLG)
            .setTitle("PIN approval")
            .setMessage("Enter the accountability PIN to apply this change immediately, or wait for the time delay.")
            .setView(box)
            .setPositiveButton("Apply now") { _, _ ->
                if (tryPin(pin.text.toString())) run(true)
            }
            .setNeutralButton("Wait for delay") { _, _ -> run(false) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun tryPin(pin: String): Boolean {
        if (Store.checkPin(pin)) return true
        val left = Store.pinBlockedLeft()
        toast(if (left > 0) "Too many wrong tries. Try again in " + fmt(left) else "Wrong PIN")
        return false
    }

    // ====================== permission state ======================
    private fun a11yOn(): Boolean {
        val s = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(this, FocusService::class.java)
        return s.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    private fun adminOn(): Boolean {
        val dpm = getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager
        return dpm.isAdminActive(ComponentName(this, AdminReceiver::class.java))
    }

    private fun batteryOk(): Boolean {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    // ====================== frame & 4-tab bottom nav ======================
    private fun render() {
        Store.applyDue()
        content.removeAllViews()
        nav.visibility = View.VISIBLE
        buildNav()
        when (screen) {
            0 -> settingsScreen()
            1 -> blockingScreen()
            2 -> focusScreen()
            3 -> aboutScreen()
            else -> settingsScreen()
        }
    }

    private fun buildNav() {
        nav.removeAllViews()
        val items = listOf(
            Triple("Settings", R.drawable.ic_tune, 0),
            Triple("Blocking", R.drawable.ic_block, 1),
            Triple("Focus", R.drawable.ic_clock, 2),
            Triple("About", R.drawable.ic_info, 3)
        )
        for ((label, ic, idx) in items) {
            val sel = screen == idx
            val item = LinearLayout(this)
            item.orientation = LinearLayout.VERTICAL
            item.gravity = Gravity.CENTER_HORIZONTAL
            val pillV = FrameLayout(this)
            pillV.setPadding(dp(18), dp(6), dp(18), dp(6))
            if (sel) pillV.background = rounded(alpha(ACC, 0x26), 16)
            pillV.addView(icon(ic, 21, if (sel) ACC else MUTED))
            val t = tv(label, 11f, if (sel) ACC else MUTED, sel)
            t.setPadding(0, dp(3), 0, 0)
            item.addView(pillV)
            item.addView(t)
            item.setOnClickListener { screen = idx; render() }
            nav.addView(item, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
    }

    // ====================== 1. SETTINGS (HOME) ======================
    private fun settingsScreen() {
        val col = scrollCol()

        // Header: "mindful." with green dot + "Own your attention." in green directly underneath.
        // No "Settings" title at the top.
        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        val brandCol = LinearLayout(this)
        brandCol.orientation = LinearLayout.VERTICAL
        brandCol.addView(brandTitle(32f))
        val tag = tv("Own your attention.", 14f, ACC, true)
        tag.setPadding(0, dp(2), 0, 0)
        brandCol.addView(tag)
        head.addView(brandCol, LinearLayout.LayoutParams(0, WRAP, 1f))
        val protNow = Store.protectOn()
        head.addView(pill(if (protNow) "Protected" else "Unprotected", if (protNow) ACC else WARN))
        col.addView(head)
        col.addView(gap(16))

        if (Store.focusActive()) col.addView(banner("Focus Mode is active right now.", ACC))
        if (!a11yOn() || !adminOn()) {
            col.addView(banner("Accessibility and Device Admin are required for full blocking and uninstall protection.", WARN))
        }

        // --- ACCOUNTABILITY PARTNER ---
        val apCard = section(col, "ACCOUNTABILITY PARTNER", R.drawable.ic_group)

        // 1) Time Delay (toggle + 24 Hours, 48 Hours, 72 Hours selectable cards, default 24 Hours)
        toggleRow(
            apCard,
            "Time Delay",
            "When enabled, weakening changes wait for the selected delay period (24, 48, or 72 hours) unless approved with the accountability PIN.",
            Store.delayEnabled()
        ) { enabled ->
            if (!enabled) {
                approveThen { ap -> report(Store.loosen("setdelay", "all:" + Store.delayHours(), ap)) }
                if (Store.protectOn() && Store.delayEnabled()) {
                    // loosen handled queueing if protected
                } else if (!Store.protectOn()) {
                    Store.setDelayEnabled(false)
                } else {
                    // queued
                }
            } else {
                Store.setDelayEnabled(true)
            }
        }

        apCard.addView(gap(6))
        apCard.addView(tv("Select delay duration (default 24 Hours):", 12f, MUTED))
        apCard.addView(gap(8))

        val presets = listOf(24, 48, 72)
        val currentHours = Store.delayHours()
        val presetRow = LinearLayout(this)
        presetRow.orientation = LinearLayout.HORIZONTAL
        for ((idx, hours) in presets.withIndex()) {
            if (idx > 0) presetRow.addView(gapW(8))
            val activePreset = currentHours == hours
            val pCard = LinearLayout(this)
            pCard.orientation = LinearLayout.VERTICAL
            pCard.gravity = Gravity.CENTER
            pCard.setPadding(dp(8), dp(12), dp(8), dp(12))
            pCard.background = if (activePreset) {
                rounded(alpha(ACC, 0x1F), 14, ACC)
            } else {
                rounded(CHIP, 14, LINE)
            }
            val titleTv = tv("${hours} Hours", 14f, if (activePreset) ACC else TXT, activePreset)
            pCard.addView(titleTv)
            pCard.setOnClickListener {
                selectDelayPreset(hours)
            }
            presetRow.addView(pCard, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
        apCard.addView(presetRow)

        // 2) Pending request countdown with Cancel
        divider(apCard)
        apCard.addView(tv("Pending Requests", 14f, TXT, true))
        apCard.addView(gap(6))
        val pend = Store.pending()
        if (pend.isEmpty()) {
            apCard.addView(tv("No pending delay countdowns", 13f, MUTED))
        } else {
            for ((i, item) in pend.withIndex()) {
                if (i > 0) divider(apCard)
                val row = LinearLayout(this)
                row.orientation = LinearLayout.HORIZONTAL
                row.gravity = Gravity.CENTER_VERTICAL
                val infoCol = LinearLayout(this)
                infoCol.orientation = LinearLayout.VERTICAL
                infoCol.addView(tv(pendingLabel(item), 14f, TXT))
                val remMs = (item.applyAt - Store.now()).coerceAtLeast(0L)
                infoCol.addView(tv("Remaining: ${fmt(remMs)}", 12f, ACC))
                row.addView(infoCol, LinearLayout.LayoutParams(0, WRAP, 1f))
                row.addView(outlineBtn("Cancel", BAD) {
                    Store.cancelPending(item.id)
                    refresh()
                })
                apCard.addView(row)
            }
        }

        // 3) Accountability PIN
        divider(apCard)
        val pinRow = LinearLayout(this)
        pinRow.orientation = LinearLayout.HORIZONTAL
        pinRow.gravity = Gravity.CENTER_VERTICAL
        val pinCol = LinearLayout(this)
        pinCol.orientation = LinearLayout.VERTICAL
        pinCol.addView(tv("Accountability PIN", 15f, TXT, true))
        val pinStatus = if (Store.hasPin()) {
            val extra = if (Store.partnerName().isNotEmpty()) " (${Store.partnerName()})" else ""
            "PIN configured$extra"
        } else {
            "No PIN set"
        }
        pinCol.addView(tv(pinStatus, 12f, if (Store.hasPin()) ACC else MUTED))
        pinRow.addView(pinCol, LinearLayout.LayoutParams(0, WRAP, 1f))
        pinRow.addView(outlineBtn(if (Store.hasPin()) "Change PIN" else "Set PIN", ACC) {
            configurePinDialog()
        })
        apCard.addView(pinRow)

        if (Store.hasPin()) {
            apCard.addView(gap(10))
            val actRow = LinearLayout(this)
            actRow.orientation = LinearLayout.HORIZONTAL
            actRow.addView(outlineBtn("Emergency Unlock", BAD) { emergencyUnlock() }, LinearLayout.LayoutParams(0, WRAP, 1f))
            actRow.addView(gapW(8))
            actRow.addView(outlineBtn("Remove PIN", MUTED) {
                approveThen { ap ->
                    report(Store.loosen("rmpartner", "", ap))
                    refresh()
                }
            }, LinearLayout.LayoutParams(0, WRAP, 1f))
            apCard.addView(actRow)
        }

        // --- ADVANCED SETTINGS ---
        val advCard = section(col, "ADVANCED SETTINGS", R.drawable.ic_tune)

        // 1) Uninstall Protection toggle
        toggleRow(
            advCard,
            "Uninstall Protection",
            "Guards mindful against uninstall, force stop, clear data, and disabling Accessibility or Device Admin.",
            Store.protectOn()
        ) { v ->
            if (v) {
                if (!a11yOn() || !adminOn()) {
                    toast("Enable Accessibility and Device Admin below first")
                } else {
                    Store.setProtect(true)
                }
            } else {
                if (Store.locked()) {
                    toast("Lock period active: ${fmt(Store.lockLeft())} remaining")
                } else {
                    approveThen { ap -> report(Store.loosen("protoff", "", ap)) }
                }
            }
        }

        // 2) Lock Period (1, 3, 7, 14, 30 days with remaining time shown)
        divider(advCard)
        val lockHeader = LinearLayout(this)
        lockHeader.orientation = LinearLayout.HORIZONTAL
        lockHeader.gravity = Gravity.CENTER_VERTICAL
        val lockTextCol = LinearLayout(this)
        lockTextCol.orientation = LinearLayout.VERTICAL
        lockTextCol.addView(tv("Lock Period", 15f, TXT, true))
        val lockSub = if (Store.locked()) {
            "Active · Remaining time: ${fmt(Store.lockLeft())}"
        } else {
            "Not locked · Choose 1, 3, 7, 14, or 30 days"
        }
        lockTextCol.addView(tv(lockSub, 12f, if (Store.locked()) ACC else MUTED))
        lockHeader.addView(lockTextCol, LinearLayout.LayoutParams(0, WRAP, 1f))
        advCard.addView(lockHeader)
        advCard.addView(gap(8))

        val lockDaysList = listOf(1, 3, 7, 14, 30)
        val lockRow1 = LinearLayout(this)
        lockRow1.orientation = LinearLayout.HORIZONTAL
        val lockRow2 = LinearLayout(this)
        lockRow2.orientation = LinearLayout.HORIZONTAL
        lockRow2.setPadding(0, dp(8), 0, 0)

        for ((idx, d) in lockDaysList.withIndex()) {
            val chip = tv("${d}d", 13f, TXT, true)
            chip.gravity = Gravity.CENTER
            chip.setPadding(dp(6), dp(9), dp(6), dp(9))
            chip.background = ripple(rounded(CHIP, 12, LINE), 12)
            chip.setOnClickListener { confirmLockDays(d) }
            val lp = LinearLayout.LayoutParams(0, WRAP, 1f)
            if (idx < 3) {
                if (idx > 0) lp.leftMargin = dp(8)
                lockRow1.addView(chip, lp)
            } else {
                if (idx > 3) lp.leftMargin = dp(8)
                lockRow2.addView(chip, lp)
            }
        }
        advCard.addView(lockRow1)
        advCard.addView(lockRow2)

        // 3) Prevent DNS Change (AdGuard DNS with RECOMMENDED badge, CleanBrowsing DNS, copy icons on right, "DNS copied")
        divider(advCard)
        toggleRow(
            advCard,
            "Prevent DNS Change",
            "Blocks Private DNS settings screens so filtering DNS cannot be bypassed.",
            Store.dnsProtect()
        ) { v ->
            if (v) {
                if (!a11yOn()) toast("Enable Accessibility below first") else Store.setDns(true)
            } else {
                approveThen { ap -> report(Store.loosen("dnsoff", "", ap)) }
            }
        }
        advCard.addView(gap(8))
        dnsPresetRow(
            advCard,
            "AdGuard DNS",
            "family.adguard-dns.com",
            recommended = true
        )
        advCard.addView(gap(8))
        dnsPresetRow(
            advCard,
            "CleanBrowsing DNS",
            "family-filter-dns.cleanbrowsing.org",
            recommended = false
        )

        // System permissions & background reliability helper
        divider(advCard)
        advCard.addView(tv("System Permissions", 14f, TXT, true))
        advCard.addView(gap(6))
        permissionRows(advCard, Store.protectOn())
    }

    private fun selectDelayPreset(hours: Int) {
        val cur = Store.delayHours()
        if (hours == cur) return
        if (hours > cur) {
            Store.setDelayHours("all", hours)
            refresh()
        } else {
            approveThen { ap ->
                report(Store.loosen("setdelay", "all:$hours", ap))
                refresh()
            }
        }
    }

    private fun pendingLabel(x: Pending): String = when (x.type) {
        "unblock" -> "Remove from Blocklist: " + labelOf(x.value)
        "whitelist" -> "Add to Whitelist: " + labelOf(x.value)
        "unwhite" -> "Remove from Whitelist: " + labelOf(x.value)
        "delsched" -> "Delete Focus schedule"
        "dnsoff" -> "Turn off Prevent DNS Change"
        "protoff" -> "Turn off Uninstall Protection"
        "rmpartner" -> "Remove Accountability PIN"
        "dateoff" -> "Turn off Date & Time lock"
        "setdelay" -> "Set Time Delay to ${x.value.substringAfter(':')} Hours"
        else -> x.type
    }

    private fun configurePinDialog() {
        val nameInput = field("Partner or label (optional)")
        nameInput.setText(Store.partnerName())
        val pinInput = field("Enter PIN (4 to 8 digits)", true)
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(24), dp(8), dp(24), 0)
        box.addView(nameInput, LinearLayout.LayoutParams(MATCH, WRAP))
        val lp = LinearLayout.LayoutParams(MATCH, WRAP)
        lp.topMargin = dp(10)
        box.addView(pinInput, lp)

        AlertDialog.Builder(this, DLG)
            .setTitle(if (Store.hasPin()) "Update Accountability PIN" else "Set Accountability PIN")
            .setMessage("Set a 4 to 8 digit PIN to require approval before weakening protection.")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val pin = pinInput.text.toString().trim()
                if (pin.length < 4 || pin.length > 8 || !pin.all { it.isDigit() }) {
                    toast("PIN must be 4 to 8 digits")
                } else {
                    val labelName = nameInput.text.toString().trim()
                    if (labelName.isNotEmpty()) Store.setPartner(labelName, pin) else Store.setPinOnly(pin)
                    toast("PIN saved")
                    refresh()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun emergencyUnlock() {
        val pin = field("Accountability PIN", true)
        val box = LinearLayout(this)
        box.setPadding(dp(24), dp(8), dp(24), 0)
        box.addView(pin, LinearLayout.LayoutParams(MATCH, WRAP))
        AlertDialog.Builder(this, DLG)
            .setTitle("Emergency unlock")
            .setMessage("Entering the valid PIN immediately clears the lock period and turns off Uninstall Protection and Prevent DNS Change.")
            .setView(box)
            .setPositiveButton("Unlock") { _, _ ->
                if (tryPin(pin.text.toString())) {
                    Store.emergencyUnlock()
                    toast("Unlocked")
                    refresh()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmLockDays(days: Int) {
        if (Store.focusActive()) {
            toast("Focus Mode is running. Changes are locked")
            return
        }
        if (!a11yOn() || !adminOn()) {
            toast("Enable Accessibility and Device Admin first")
            return
        }
        AlertDialog.Builder(this, DLG)
            .setTitle("Lock for $days ${if (days == 1) "day" else "days"}?")
            .setMessage("For $days ${if (days == 1) "day" else "days"}, Uninstall Protection cannot be turned off early without emergency PIN unlock.")
            .setPositiveButton("Lock") { _, _ ->
                Store.extendLock(days)
                toast("Locked for $days ${if (days == 1) "day" else "days"}")
                refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun dnsPresetRow(c: LinearLayout, title: String, host: String, recommended: Boolean) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(14), dp(10), dp(6), dp(10))
        row.background = ripple(rounded(CHIP, 14, if (recommended) alpha(ACC, 0x70) else LINE), 14)

        val info = LinearLayout(this)
        info.orientation = LinearLayout.VERTICAL

        val topLine = LinearLayout(this)
        topLine.orientation = LinearLayout.HORIZONTAL
        topLine.gravity = Gravity.CENTER_VERTICAL
        topLine.addView(tv(title, 14f, TXT, true))
        if (recommended) {
            topLine.addView(gapW(8))
            val badge = tv("RECOMMENDED", 10f, ACC, true)
            badge.setPadding(dp(8), dp(2), dp(8), dp(2))
            badge.background = rounded(alpha(ACC, 0x1F), 8, alpha(ACC, 0x66))
            topLine.addView(badge)
        }
        info.addView(topLine)
        info.addView(tv(host, 13f, MUTED))

        row.addView(info, LinearLayout.LayoutParams(0, WRAP, 1f))

        val cp = icon(R.drawable.ic_copy, 40, ACC)
        cp.setPadding(dp(10), dp(10), dp(10), dp(10))
        cp.setOnClickListener { copyDns(title, host) }
        row.addView(cp)
        row.setOnClickListener { copyDns(title, host) }
        c.addView(row)
    }

    // ====================== 2. BLOCKING ======================
    private fun blockingScreen() {
        val col = scrollCol()

        val topRow = LinearLayout(this)
        topRow.orientation = LinearLayout.HORIZONTAL
        topRow.gravity = Gravity.CENTER_VERTICAL
        topRow.addView(tv("Blocking", 26f, TXT, true), LinearLayout.LayoutParams(0, WRAP, 1f))
        topRow.addView(
            infoIcon(
                "Blocking & Priority",
                "Blocklist always has priority over Whitelist. Any app on the Blocklist is blocked even if it also appears on the Whitelist or during Focus Mode."
            )
        )
        col.addView(topRow)
        col.addView(gap(12))

        val seg = LinearLayout(this)
        seg.orientation = LinearLayout.HORIZONTAL
        seg.background = rounded(CHIP, 24, LINE)
        seg.setPadding(dp(4), dp(4), dp(4), dp(4))
        val tabNames = arrayOf("Blocklist", "Whitelist")
        for (i in 0..1) {
            val t = tv(tabNames[i], 15f, if (listTab == i) Color.BLACK else MUTED, true)
            t.gravity = Gravity.CENTER
            t.setPadding(0, dp(10), 0, dp(10))
            if (listTab == i) t.background = ripple(rounded(ACC, 20), 20, 0x33000000)
            t.setOnClickListener { listTab = i; render() }
            seg.addView(t, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
        col.addView(seg)
        col.addView(gap(14))

        val set = if (listTab == 0) Store.blocked() else Store.white()
        val statusBar = LinearLayout(this)
        statusBar.orientation = LinearLayout.HORIZONTAL
        statusBar.gravity = Gravity.CENTER_VERTICAL
        val chip = tv("Apps (${set.size})", 13f, ACC, true)
        chip.setPadding(dp(14), dp(6), dp(14), dp(6))
        chip.background = rounded(alpha(ACC, 0x1A), 16, alpha(ACC, 0x55))
        statusBar.addView(chip)
        statusBar.addView(gapW(8))
        statusBar.addView(
            infoIcon(
                if (listTab == 0) "Blocklist" else whitelistInfoTitle,
                if (listTab == 0)
                    "Blocklist apps are blocked whenever Accessibility enforcement is active. Blocklist always takes priority over Whitelist."
                else
                    whitelistInfoMsg
            )
        )
        col.addView(statusBar)
        col.addView(gap(10))

        val hint = if (listTab == 0) {
            "Blocklist always has priority over Whitelist. Uninstalled apps remain listed so they stay blocked if reinstalled."
        } else {
            "Whitelisted apps remain allowed during Focus Mode unless also on the Blocklist."
        }
        col.addView(tv(hint, 13f, MUTED))
        col.addView(gap(14))

        if (set.isEmpty()) {
            val e = LinearLayout(this)
            e.orientation = LinearLayout.VERTICAL
            e.gravity = Gravity.CENTER_HORIZONTAL
            e.setPadding(0, dp(72), 0, 0)
            e.addView(icon(R.drawable.ic_list, 38, alpha(MUTED, 0x80)))
            val et = tv("Empty List", 16f, MUTED)
            et.setPadding(0, dp(12), 0, dp(4))
            e.addView(et)
            e.addView(tv("Tap Add Apps below to select apps", 13f, alpha(MUTED, 0xB0)))
            col.addView(e, LinearLayout.LayoutParams(MATCH, WRAP))
        }

        for (p in set.sortedBy { labelOf(it).lowercase() }) {
            val r = LinearLayout(this)
            r.orientation = LinearLayout.HORIZONTAL
            r.gravity = Gravity.CENTER_VERTICAL
            r.setPadding(dp(14), dp(10), dp(6), dp(10))
            r.background = rounded(CARD, 16, LINE)
            r.addView(appIcon(p, 38))
            val tx = LinearLayout(this)
            tx.orientation = LinearLayout.VERTICAL
            tx.setPadding(dp(14), 0, dp(6), 0)
            tx.addView(tv(labelOf(p), 15f))
            if (listTab == 1 && Store.blocked().contains(p)) {
                tx.addView(tv("Blocked (Blocklist has priority)", 12f, BAD))
            } else if (!installed(p)) {
                tx.addView(tv(if (listTab == 0) "Not installed · Stays blocked" else "Not installed", 12f, MUTED))
            }
            r.addView(tx, LinearLayout.LayoutParams(0, WRAP, 1f))
            val del = icon(R.drawable.ic_delete, 22, BAD)
            del.setPadding(dp(12), dp(12), dp(12), dp(12))
            del.layoutParams = ViewGroup.LayoutParams(dp(46), dp(46))
            del.setOnClickListener { removeFromList(p) }
            r.addView(del)
            val lp = LinearLayout.LayoutParams(MATCH, WRAP)
            lp.bottomMargin = dp(10)
            col.addView(r, lp)
        }

        col.addView(gap(8))
        val addBtn = outlineBtn(if (listTab == 0) "+ Add to Blocklist" else "+ Add to Whitelist", ACC) {
            if (listTab == 0) editBlock() else editWhite()
        }
        col.addView(addBtn, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    private fun removeFromList(p: String) {
        if (listTab == 0) {
            approveThen { ap -> report(Store.loosen("unblock", p, ap)); refresh() }
        } else {
            approveThen { ap -> report(Store.loosen("unwhite", p, ap)); refresh() }
        }
    }

    private fun editBlock() {
        val old = Store.blocked()
        pickApps("Select Blocklist Apps", old) { sel ->
            val added = sel - old
            val removed = old - sel
            Store.setBlocked(old + added)
            if (removed.isNotEmpty()) {
                approveThen { ap ->
                    var queued = false
                    for (p in removed) if (Store.loosen("unblock", p, ap) == "queued") queued = true
                    if (queued) toast("Removal applies after the time delay")
                    refresh()
                }
            }
            refresh()
        }
    }

    private fun editWhite() {
        val old = Store.white()
        pickApps("Select Whitelist Apps", old) { sel ->
            val added = sel - old
            val removed = old - sel
            if (added.isNotEmpty() || removed.isNotEmpty()) {
                approveThen { ap ->
                    var queued = false
                    for (p in added) if (Store.loosen("whitelist", p, ap) == "queued") queued = true
                    for (p in removed) if (Store.loosen("unwhite", p, ap) == "queued") queued = true
                    if (queued) toast("Whitelist changes apply after the time delay")
                    refresh()
                }
            }
        }
    }

    private class AppItem(val label: String, val pkg: String)
    private class Holder(val icon: ImageView, val name: TextView, val cb: CheckBox)

    private fun pickApps(title: String, current: Set<String>, onDone: (Set<String>) -> Unit) {
        val checked = HashSet<String>(current)
        val all = ArrayList<AppItem>()
        val shown = ArrayList<AppItem>()
        val seen = HashSet<String>()

        val search = field("Search apps")
        val spin = ProgressBar(this)
        spin.indeterminateTintList = ColorStateList.valueOf(ACC)
        val listV = ListView(this)
        listV.divider = null
        listV.dividerHeight = 0
        listV.isVerticalScrollBarEnabled = false
        listV.selector = ColorDrawable(Color.TRANSPARENT)
        listV.visibility = View.GONE

        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = shown.size
            override fun getItem(i: Int): Any = shown[i]
            override fun getItemId(i: Int): Long = i.toLong()
            override fun getView(i: Int, convert: View?, parent: ViewGroup): View {
                val item = shown[i]
                val row: View
                val h: Holder
                if (convert == null) {
                    val r = LinearLayout(this@MainActivity)
                    r.orientation = LinearLayout.HORIZONTAL
                    r.gravity = Gravity.CENTER_VERTICAL
                    r.setPadding(0, dp(7), 0, dp(7))
                    val ic = ImageView(this@MainActivity)
                    r.addView(ic, LinearLayout.LayoutParams(dp(38), dp(38)))
                    val n = tv("", 15f)
                    n.setPadding(dp(14), 0, dp(8), 0)
                    n.maxLines = 1
                    n.ellipsize = TextUtils.TruncateAt.END
                    r.addView(n, LinearLayout.LayoutParams(0, WRAP, 1f))
                    val cb = CheckBox(this@MainActivity)
                    val st = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
                    cb.buttonTintList = ColorStateList(st, intArrayOf(ACC, MUTED))
                    cb.isClickable = false
                    cb.isFocusable = false
                    r.addView(cb)
                    h = Holder(ic, n, cb)
                    r.tag = h
                    row = r
                } else {
                    row = convert
                    h = convert.tag as Holder
                }
                h.name.text = item.label
                h.cb.isChecked = checked.contains(item.pkg)
                bindIcon(h.icon, item.pkg)
                return row
            }
        }
        listV.adapter = adapter
        listV.setOnItemClickListener { _, _, pos, _ ->
            val a = shown[pos]
            if (!checked.add(a.pkg)) checked.remove(a.pkg)
            adapter.notifyDataSetChanged()
        }

        fun applyFilter(q: String) {
            shown.clear()
            for (a in all) if (q.isEmpty() || a.label.lowercase().contains(q)) shown.add(a)
            adapter.notifyDataSetChanged()
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                applyFilter(s.toString().lowercase().trim())
            }
        })

        val frame = FrameLayout(this)
        frame.addView(listV, FrameLayout.LayoutParams(MATCH, MATCH))
        frame.addView(spin, FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER))
        val wrap = LinearLayout(this)
        wrap.orientation = LinearLayout.VERTICAL
        wrap.setPadding(dp(20), dp(8), dp(20), 0)
        wrap.addView(search, LinearLayout.LayoutParams(MATCH, WRAP))
        val flp = LinearLayout.LayoutParams(MATCH, (resources.displayMetrics.heightPixels * 0.5).toInt())
        flp.topMargin = dp(10)
        wrap.addView(frame, flp)

        AlertDialog.Builder(this, DLG)
            .setTitle(title)
            .setView(wrap)
            .setPositiveButton("Save") { _, _ ->
                val res = HashSet<String>(current.filter { !seen.contains(it) })
                res.addAll(checked.filter { seen.contains(it) })
                onDone(res)
            }
            .setNegativeButton("Cancel", null)
            .show()

        try {
            ioPool.execute {
                val pm = packageManager
                val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val ids = HashSet<String>()
                val items = ArrayList<AppItem>()
                try {
                    for (r in pm.queryIntentActivities(q, 0)) {
                        val pkg = r.activityInfo.packageName
                        if (pkg == packageName || !ids.add(pkg)) continue
                        items.add(AppItem(r.loadLabel(pm).toString(), pkg))
                    }
                } catch (e: Exception) {
                }
                items.sortBy { it.label.lowercase() }
                ui.post {
                    if (!isFinishing && !isDestroyed) {
                        seen.addAll(ids)
                        all.addAll(items)
                        spin.visibility = View.GONE
                        listV.visibility = View.VISIBLE
                        applyFilter(search.text.toString().lowercase().trim())
                    }
                }
            }
        } catch (e: Exception) {
        }
    }

    // ====================== 3. FOCUS ======================
    private fun focusScreen() {
        val col = scrollCol()
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.addView(tv("Focus", 26f, TXT, true), LinearLayout.LayoutParams(0, WRAP, 1f))
        bar.addView(
            infoIcon(
                "Focus Mode",
                "During an active schedule, only Whitelisted apps and essential system apps stay open. Everything else returns to Home, and Blocklist always takes priority."
            )
        )
        col.addView(bar)
        col.addView(gap(12))

        if (Store.focusActive()) {
            col.addView(banner("Focus Mode is currently active.", ACC))
        }

        val schedCard = section(col, "Schedules", R.drawable.ic_clock)
        val sc = Store.schedules()
        if (sc.isEmpty()) {
            schedCard.addView(tv("No schedules configured yet.", 14f, MUTED))
        } else {
            for ((i, s) in sc.withIndex()) {
                if (i > 0) divider(schedCard)
                val r = LinearLayout(this)
                r.orientation = LinearLayout.HORIZONTAL
                r.gravity = Gravity.CENTER_VERTICAL
                val tx = LinearLayout(this)
                tx.orientation = LinearLayout.VERTICAL
                tx.addView(tv(hm(s.start) + " – " + hm(s.end), 18f, TXT, true))
                tx.addView(tv(daysText(s.days), 12f, MUTED))
                r.addView(tx, LinearLayout.LayoutParams(0, WRAP, 1f))

                val editBtn = outlineBtn("Edit", ACC) { editSchedule(s) }
                r.addView(editBtn)
                r.addView(gapW(6))

                val del = icon(R.drawable.ic_delete, 22, BAD)
                del.setPadding(dp(10), dp(10), dp(10), dp(10))
                del.layoutParams = ViewGroup.LayoutParams(dp(42), dp(42))
                del.setOnClickListener {
                    approveThen { ap -> report(Store.loosen("delsched", s.id.toString(), ap)); refresh() }
                }
                r.addView(del)
                schedCard.addView(r)
            }
        }
        schedCard.addView(gap(12))
        schedCard.addView(outlineBtn("+ Add Schedule", ACC) { addSchedule() }, LinearLayout.LayoutParams(MATCH, WRAP))

        // Whitelist section with info icon and explanation text
        val wlCard = section(col, "Whitelist", R.drawable.ic_list)
        val wlHead = LinearLayout(this)
        wlHead.orientation = LinearLayout.HORIZONTAL
        wlHead.gravity = Gravity.CENTER_VERTICAL
        wlHead.addView(tv("Allowed During Focus", 15f, TXT, true), LinearLayout.LayoutParams(0, WRAP, 1f))
        wlHead.addView(infoIcon(whitelistInfoTitle, whitelistInfoMsg))
        wlCard.addView(wlHead)
        wlCard.addView(gap(6))
        wlCard.addView(tv(whitelistInfoMsg, 13f, MUTED))
        wlCard.addView(gap(10))

        val wl = Store.white().sortedBy { labelOf(it).lowercase() }
        if (wl.isEmpty()) {
            wlCard.addView(tv("No whitelisted apps selected.", 13f, MUTED))
        } else {
            for (pkg in wl) {
                val itemRow = LinearLayout(this)
                itemRow.orientation = LinearLayout.HORIZONTAL
                itemRow.gravity = Gravity.CENTER_VERTICAL
                itemRow.setPadding(0, dp(4), 0, dp(4))
                itemRow.addView(appIcon(pkg, 28))
                itemRow.addView(gapW(10))
                val nameTv = tv(labelOf(pkg), 14f, TXT)
                itemRow.addView(nameTv, LinearLayout.LayoutParams(0, WRAP, 1f))
                if (Store.blocked().contains(pkg)) {
                    itemRow.addView(tv("Blocklist priority", 11f, BAD))
                }
                wlCard.addView(itemRow)
            }
        }
        wlCard.addView(gap(12))
        wlCard.addView(outlineBtn("Manage Whitelist", ACC) { editWhite() }, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    private fun addSchedule() {
        val d1 = TimePickerDialog(this, DLG, { _, sh, sm ->
            val d2 = TimePickerDialog(this, DLG, { _, eh, em ->
                pickDays(127) { mask ->
                    Store.addSchedule(sh * 60 + sm, eh * 60 + em, mask)
                    refresh()
                }
            }, 6, 0, true)
            d2.setTitle("End time")
            d2.show()
        }, 22, 30, true)
        d1.setTitle("Start time")
        d1.show()
    }

    private fun editSchedule(s: Schedule) {
        val d1 = TimePickerDialog(this, DLG, { _, sh, sm ->
            val d2 = TimePickerDialog(this, DLG, { _, eh, em ->
                pickDays(s.days) { mask ->
                    Store.updateSchedule(s.id, sh * 60 + sm, eh * 60 + em, mask)
                    refresh()
                }
            }, s.end / 60, s.end % 60, true)
            d2.setTitle("End time")
            d2.show()
        }, s.start / 60, s.start % 60, true)
        d1.setTitle("Start time")
        d1.show()
    }

    private fun pickDays(initialMask: Int, done: (Int) -> Unit) {
        val checked = BooleanArray(7) { i -> ((initialMask shr i) and 1) == 1 }
        AlertDialog.Builder(this, DLG)
            .setTitle("Which days?")
            .setMultiChoiceItems(dayNames, checked) { _, i, v -> checked[i] = v }
            .setPositiveButton("OK") { _, _ ->
                var mask = 0
                for (i in 0..6) if (checked[i]) mask = mask or (1 shl i)
                if (mask == 0) toast("Pick at least one day") else done(mask)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ====================== 4. ABOUT ======================
    private fun aboutScreen() {
        val col = scrollCol()

        // App Identity
        val idCard = card(col)
        idCard.addView(brandTitle(30f))
        idCard.addView(tv("Own your attention.", 14f, ACC, true))
        idCard.addView(gap(6))
        idCard.addView(tv("Version 4.2 · Package com.focuslock.app", 13f, MUTED))
        idCard.addView(tv("Made by Rezoan Hossen · mrhisonline@gmail.com", 13f, MUTED))

        // Why mindful?
        val whyCard = section(col, "Why mindful?", R.drawable.ic_info)
        whyCard.addView(
            tv(
                "Constant notifications, infinite feeds, and impulse opens fragment your day before you notice. mindful. creates deliberate friction and scheduled quiet windows so your attention stays aligned with what matters.",
                14f,
                TXT
            )
        )

        // Our Philosophy card
        val philCard = section(col, "Our Philosophy", R.drawable.ic_group)
        philCard.addView(
            tv(
                "Calm restraint over constant policing. Intentional friction—such as time delays, accountability PINs, and scheduled focus blocks—helps you pause before acting on impulse while keeping you in charge of your habits.",
                14f,
                TXT
            )
        )

        // Privacy First + "Fully offline · No internet permission"
        val privCard = section(col, "Privacy First", R.drawable.ic_block)
        privCard.addView(
            tv(
                "Your blocklists, whitelists, schedules, and settings stay local on your device. No cloud accounts, no remote tracking, and no external servers.",
                14f,
                TXT
            )
        )
        privCard.addView(gap(10))
        privCard.addView(tv("Fully offline · No internet permission", 14f, ACC, true))

        // Separate Settings Backup section below
        val bkCard = section(col, "Settings Backup", R.drawable.ic_list)
        bkCard.addView(
            tv(
                "Export or import your blocklist, whitelist, focus schedules, delay settings, and protection switches as JSON. The PIN and Lock Period are never exported.",
                13f,
                MUTED
            )
        )
        bkCard.addView(gap(14))
        val br = LinearLayout(this)
        br.orientation = LinearLayout.HORIZONTAL
        br.addView(outlineBtn("Export", ACC) { exportSettings() }, LinearLayout.LayoutParams(0, WRAP, 1f))
        br.addView(gapW(12))
        br.addView(outlineBtn("Import", ACC) { importSettings() }, LinearLayout.LayoutParams(0, WRAP, 1f))
        bkCard.addView(br)
        if (Store.protectOn()) {
            bkCard.addView(gap(10))
            bkCard.addView(tv("Turn off Uninstall Protection before importing a backup.", 12f, WARN))
        }
    }

    private fun exportSettings() {
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "application/json"
        i.putExtra(Intent.EXTRA_TITLE, "mindful-settings.json")
        try {
            startActivityForResult(i, REQ_EXPORT)
        } catch (e: Exception) {
            toast("No file manager found")
        }
    }

    private fun importSettings() {
        if (Store.focusActive()) {
            toast("Focus Mode is running. Changes are locked")
            return
        }
        if (Store.protectOn()) {
            toast("Turn off Uninstall protection before importing")
            return
        }
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "*/*"
        try {
            startActivityForResult(i, REQ_IMPORT)
        } catch (e: Exception) {
            toast("No file manager found")
        }
    }

    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        val uri = data?.data
        if (res != RESULT_OK || uri == null) return
        if (req == REQ_EXPORT) {
            try {
                contentResolver.openOutputStream(uri)?.use { it.write(Store.exportJson().toByteArray(Charsets.UTF_8)) }
                toast("Settings exported")
            } catch (e: Exception) {
                toast("Could not write the file")
            }
        } else if (req == REQ_IMPORT) {
            try {
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes == null || bytes.size > 1000000) {
                    toast("Could not read the file")
                    return
                }
                val err = Store.importJson(String(bytes, Charsets.UTF_8))
                if (err == null) {
                    toast("Settings imported")
                    refresh()
                } else {
                    toast(err)
                }
            } catch (e: Exception) {
                toast("Could not read the file")
            }
        }
    }

    private fun permRow(
        c: LinearLayout,
        title: String,
        info: String,
        ok: Boolean,
        locked: Boolean,
        btn: String,
        note: String? = null,
        action: () -> Unit
    ) {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        r.gravity = Gravity.CENTER_VERTICAL
        val tx = LinearLayout(this)
        tx.orientation = LinearLayout.VERTICAL
        tx.addView(tv(title, 15f))
        tx.addView(tv(if (ok) "Enabled" else "Required", 12f, if (ok) ACC else WARN))
        r.addView(tx, LinearLayout.LayoutParams(0, WRAP, 1f))
        r.addView(infoIcon(title, info))
        if (!ok && !locked) {
            r.addView(gapW(10))
            r.addView(outlineBtn(btn) { action() })
        }
        c.addView(r)
        if (note != null && !ok) {
            val n = tv(note, 12f, MUTED)
            n.setPadding(0, dp(6), 0, 0)
            c.addView(n)
        }
    }

    private fun permissionRows(pm: LinearLayout, prot: Boolean) {
        permRow(
            pm,
            "Accessibility service",
            "Needed to block apps and to close pages that could disable mindful.",
            a11yOn(),
            prot,
            "Enable",
            note = "Can't turn it on? Open App info, tap the three dots at the top right, then Allow restricted settings."
        ) {
            safeStart(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        divider(pm)
        permRow(
            pm,
            "Device admin",
            "Makes the system refuse to uninstall mindful until admin is turned off.",
            adminOn(),
            prot,
            "Enable"
        ) {
            val i = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
            i.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, ComponentName(this, AdminReceiver::class.java))
            i.putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "Needed for uninstall protection.")
            safeStart(i)
        }
        divider(pm)
        permRow(
            pm,
            "Battery: unrestricted",
            "Stops the phone from killing the blocker in the background.",
            batteryOk(),
            prot,
            "Allow"
        ) {
            safeStart(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
        divider(pm)
        permRow(
            pm,
            "Autostart (Xiaomi / Redmi)",
            "Turn mindful on in the Autostart list so it restarts after reboot.",
            false,
            prot,
            "Open"
        ) {
            val i = Intent()
            i.component = ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
            safeStart(i)
        }
        divider(pm)
        permRow(
            pm,
            "Restricted settings",
            "Android 13+ may grey out Accessibility for sideloaded APKs. Open App info > three dots > Allow restricted settings.",
            false,
            prot,
            "App info"
        ) {
            safeStart(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }
}
