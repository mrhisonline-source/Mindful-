package com.focuslock.app

import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.telecom.TelecomManager
import android.view.inputmethod.InputMethodManager

object Policy {
    private var cache: Set<String> = emptySet()
    private var cacheAt = 0L
    private var label = ""

    private var labelRe: Regex? = null
    private val dnsRe = Regex("(?<![\p{L}\p{N}])dns(?![\p{L}\p{N}])")
    private val dateWords = listOf(
        "set date", "set time", "network-provided time", "automatic date",
        "select time zone", "set time zone", "automatic time zone"
    )
    private val guardedWords = listOf(
        "settings", "packageinstaller", "securitycenter", "permissioncontroller",
        "appmanager", "cleanmaster", "powerkeeper", "safecenter", "vending"
    )

    fun isGuarded(pkg: String): Boolean {
        val l = pkg.lowercase()
        return guardedWords.any { l.contains(it) }
    }

    private fun looksEssential(pkg: String): Boolean {
        val l = pkg.lowercase()
        return l.contains("incallui") || l.contains("dialer") || l.contains("telecom") ||
            l == "com.android.phone" || l.contains("emergency")
    }

    private fun essentials(c: Context): Set<String> {
        val t = System.currentTimeMillis()
        if (cache.isNotEmpty() && t - cacheAt < 60000) return cache
        val s = HashSet<String>()
        s.add(c.packageName)
        s.add("android")
        s.add("com.android.systemui")
        val pm = c.packageManager
        try {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            for (r in pm.queryIntentActivities(home, 0)) s.add(r.activityInfo.packageName)
        } catch (e: Exception) {
        }
        try {
            val imm = c.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            for (i in imm.inputMethodList) s.add(i.packageName)
        } catch (e: Exception) {
        }
        try {
            val tm = c.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            tm.defaultDialerPackage?.let { s.add(it) }
        } catch (e: Exception) {
        }
        try {
            Telephony.Sms.getDefaultSmsPackage(c)?.let { s.add(it) }
        } catch (e: Exception) {
        }
        cache = s
        cacheAt = t
        return s
    }

    // Blocklist ALWAYS has priority over Whitelist, even during Focus Mode.
    fun shouldBlock(c: Context, pkg: String): Boolean {
        if (pkg.isEmpty() || pkg == c.packageName) return false
        if (Store.blocked().contains(pkg)) return true
        if (essentials(c).contains(pkg) || looksEssential(pkg)) return false
        if (Store.white().contains(pkg)) return false
        return Store.focusActive()
    }

    fun needsScreenScan(): Boolean = Store.dnsProtect() || Store.protectOn()

    private fun appLabel(c: Context): String {
        if (label.isEmpty()) {
            label = try {
                c.applicationInfo.loadLabel(c.packageManager).toString().lowercase()
            } catch (e: Exception) {
                "mindful"
            }
        }
        return label
    }

    private fun labelRegex(c: Context): Regex {
        var r = labelRe
        if (r == null) {
            r = Regex("(?<![\p{L}\p{N}])" + Regex.escape(appLabel(c)) + "(?![\p{L}\p{N}])")
            labelRe = r
        }
        return r
    }

    fun screenForbidden(c: Context, text: String): Boolean {
        if (Store.protectOn() && labelRegex(c).containsMatchIn(text)) return true
        if (Store.dnsProtect() && (text.contains("private dns") || dnsRe.containsMatchIn(text))) return true
        if (Store.protectOn() && Store.dateLock() && dateWords.any { text.contains(it) }) return true
        return false
    }
}
