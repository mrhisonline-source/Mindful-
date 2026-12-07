package com.focuslock.app

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Calendar
import java.util.UUID

class Schedule(val id: Long, val start: Int, val end: Int, val days: Int)
class Pending(val id: Long, val type: String, val value: String, val applyAt: Long)

object Store {
    const val DAY_MS = 24L * 60 * 60 * 1000
    const val HOUR_MS = 60L * 60 * 1000
    private var sp: SharedPreferences? = null
    private var app: Context? = null
    private var cacheT = 0L
    private var cacheEl = 0L

    @Synchronized
    fun init(c: Context) {
        if (sp == null) {
            app = c.applicationContext
            sp = app!!.getSharedPreferences("focuslock", Context.MODE_PRIVATE)
        }
    }

    private fun p(): SharedPreferences = sp!!

    // Tamper-resistant clock: inside one boot it follows elapsedRealtime, so changing the
    // phone clock does not skip delays or the uninstall lock.
    @Synchronized
    fun now(): Long {
        val wall = System.currentTimeMillis()
        val el = SystemClock.elapsedRealtime()
        if (cacheEl != 0L && el >= cacheEl && el - cacheEl < 2000) return cacheT + (el - cacheEl)
        val boot = try {
            Settings.Global.getInt(app!!.contentResolver, "boot_count", -1)
        } catch (e: Exception) {
            -1
        }
        val s = p()
        var t = s.getLong("t_trusted", 0L)
        if (t == 0L) {
            t = wall
        } else {
            val lw = s.getLong("t_wall", wall)
            val le = s.getLong("t_el", 0L)
            val lb = s.getInt("t_boot", -2)
            if (lb == boot && el >= le) {
                t += (el - le)
            } else {
                t += (wall - lw).coerceIn(0L, 12L * 60 * 60 * 1000)
            }
        }
        s.edit().putLong("t_trusted", t).putLong("t_wall", wall).putLong("t_el", el).putInt("t_boot", boot).apply()
        cacheT = t
        cacheEl = el
        return t
    }

    // ---- Time Delay (enabled toggle + 24h / 48h / 72h preset support, default 24h) ----
    fun delayEnabled(): Boolean = p().getBoolean("delay_enabled", true)
    fun setDelayEnabled(v: Boolean) { p().edit().putBoolean("delay_enabled", v).apply() }

    private val legacyDelayKeys = arrayOf("lists", "sched", "dns", "prot", "partner")
    fun delayHours(key: String = "all"): Int {
        val s = p()
        if (s.contains("dh_all")) return s.getInt("dh_all", 24).coerceIn(1, 72)
        var m = 0
        for (k in legacyDelayKeys) m = maxOf(m, s.getInt("dh_" + k, 24))
        return if (m == 0) 24 else m.coerceIn(1, 72)
    }

    fun setDelayHours(key: String, h: Int) {
        p().edit().putInt("dh_all", h.coerceIn(1, 72)).apply()
    }

    private fun delayMs(): Long = if (delayEnabled()) delayHours("all") * HOUR_MS else 0L

    // ---- optional Date & Time lock ----
    fun dateLock(): Boolean = p().getBoolean("datelock", false)
    fun setDateLock(v: Boolean) { p().edit().putBoolean("datelock", v).apply() }

    // ---- protection ----
    fun protectFlag(): Boolean = p().getBoolean("prot", false)
    fun setProtect(v: Boolean) { p().edit().putBoolean("prot", v).apply() }
    fun protectOn(): Boolean = protectFlag() || locked()
    fun dnsProtect(): Boolean = p().getBoolean("dns", false)
    fun setDns(v: Boolean) { p().edit().putBoolean("dns", v).apply() }

    // ---- uninstall lock (1, 3, 7, 14, 30 days) ----
    fun lockUntil(): Long = p().getLong("lock", 0L)
    fun locked(): Boolean = lockUntil() > now()
    fun lockLeft(): Long = (lockUntil() - now()).coerceAtLeast(0L)
    fun extendLock(days: Int) {
        val t = now() + days * DAY_MS
        val e = p().edit().putBoolean("prot", true)
        if (t > lockUntil()) e.putLong("lock", t)
        e.apply()
    }

    // ---- accountability partner / PIN (offline) ----
    private fun hash(pin: String, salt: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest((salt + pin).toByteArray())
        return d.joinToString("") { "%02x".format(it) }
    }

    fun hasPin(): Boolean = p().getString("phash", null) != null
    fun hasPartner(): Boolean = p().getString("pname", null) != null || hasPin()
    fun partnerName(): String {
        val n = p().getString("pname", "") ?: ""
        return if (n.isNotEmpty()) n else if (hasPin()) "Accountability PIN" else ""
    }

    fun setPartner(name: String, pin: String) {
        val salt = UUID.randomUUID().toString()
        val cleanName = name.trim().ifEmpty { "Accountability Partner" }
        p().edit()
            .putString("pname", cleanName)
            .putString("psalt", salt)
            .putString("phash", hash(pin, salt))
            .apply()
    }

    fun setPinOnly(pin: String) {
        val salt = UUID.randomUUID().toString()
        val existingName = p().getString("pname", null) ?: "Accountability Partner"
        p().edit()
            .putString("pname", existingName)
            .putString("psalt", salt)
            .putString("phash", hash(pin, salt))
            .apply()
    }

    fun pinBlockedLeft(): Long = (p().getLong("pin_block", 0L) - now()).coerceAtLeast(0L)

    fun checkPin(pin: String): Boolean {
        if (pinBlockedLeft() > 0) return false
        val salt = p().getString("psalt", "") ?: ""
        val stored = p().getString("phash", "") ?: ""
        if (stored.isEmpty()) return true
        val ok = hash(pin, salt) == stored
        val e = p().edit()
        if (ok) {
            e.putInt("pin_fail", 0)
        } else {
            val f = p().getInt("pin_fail", 0) + 1
            if (f >= 5) e.putInt("pin_fail", 0).putLong("pin_block", now() + 30L * 60 * 1000) else e.putInt("pin_fail", f)
        }
        e.apply()
        return ok
    }

    // Emergency: the PIN unlocks everything at once.
    fun emergencyUnlock() {
        p().edit()
            .putLong("lock", 0L)
            .putBoolean("prot", false)
            .putBoolean("dns", false)
            .putBoolean("datelock", false)
            .putString("pending", "[]")
            .apply()
    }

    fun clearPartner() {
        p().edit().remove("pname").remove("psalt").remove("phash").apply()
    }

    // ---- app lists ----
    fun blocked(): MutableSet<String> = HashSet<String>(p().getStringSet("blocked", emptySet())!!)
    fun white(): MutableSet<String> = HashSet<String>(p().getStringSet("white", emptySet())!!)
    fun setBlocked(s: Set<String>) { p().edit().putStringSet("blocked", HashSet<String>(s)).apply() }
    fun setWhite(s: Set<String>) { p().edit().putStringSet("white", HashSet<String>(s)).apply() }

    // ---- schedules ----
    fun schedules(): List<Schedule> {
        val a = JSONArray(p().getString("schedules", "[]"))
        val out = ArrayList<Schedule>()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            out.add(Schedule(o.getLong("id"), o.getInt("s"), o.getInt("e"), o.getInt("d")))
        }
        return out
    }

    private fun saveSchedules(l: List<Schedule>) {
        val a = JSONArray()
        for (s in l) {
            a.put(JSONObject().put("id", s.id).put("s", s.start).put("e", s.end).put("d", s.days))
        }
        p().edit().putString("schedules", a.toString()).apply()
    }

    fun addSchedule(start: Int, end: Int, days: Int) {
        val l = ArrayList<Schedule>(schedules())
        l.add(Schedule(nextId(), start, end, days))
        saveSchedules(l)
    }

    fun updateSchedule(id: Long, start: Int, end: Int, days: Int) {
        val l = schedules().map { if (it.id == id) Schedule(id, start, end, days) else it }
        saveSchedules(l)
    }

    private fun has(mask: Int, d: Int): Boolean = ((mask shr d) and 1) == 1

    fun focusActive(): Boolean {
        val c = Calendar.getInstance()
        val m = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        val dow = c.get(Calendar.DAY_OF_WEEK) - 1
        val prev = (dow + 6) % 7
        for (s in schedules()) {
            if (s.start == s.end) {
                if (has(s.days, dow)) return true
            } else if (s.start < s.end) {
                if (m >= s.start && m < s.end && has(s.days, dow)) return true
            } else {
                if (m >= s.start && has(s.days, dow)) return true
                if (m < s.end && has(s.days, prev)) return true
            }
        }
        return false
    }

    // ---- settings backup (export / import) ----
    // The PIN, lock period, pending changes and the trusted clock are NEVER exported.
    fun exportJson(): String {
        val o = JSONObject()
        o.put("app", "mindful")
        o.put("format", 1)
        o.put("blocked", JSONArray(blocked().sorted()))
        o.put("white", JSONArray(white().sorted()))
        val sa = JSONArray()
        for (s in schedules()) sa.put(JSONObject().put("s", s.start).put("e", s.end).put("d", s.days))
        o.put("schedules", sa)
        o.put("delayEnabled", delayEnabled())
        o.put("delay", delayHours())
        o.put("prot", protectFlag())
        o.put("dns", dnsProtect())
        o.put("datelock", dateLock())
        return o.toString(2)
    }

    @Synchronized
    fun importJson(text: String): String? {
        if (focusActive()) return "Focus Mode is running. Changes are locked"
        if (protectOn()) return "Turn off Uninstall protection before importing"
        try {
            val o = JSONObject(text)
            if (o.optString("app") != "mindful") return "This is not a mindful backup file"
            val b = HashSet<String>()
            val ba = o.optJSONArray("blocked") ?: JSONArray()
            for (i in 0 until ba.length()) b.add(ba.getString(i))
            val w = HashSet<String>()
            val wa = o.optJSONArray("white") ?: JSONArray()
            for (i in 0 until wa.length()) w.add(wa.getString(i))
            val list = ArrayList<Schedule>()
            val sa = o.optJSONArray("schedules") ?: JSONArray()
            for (i in 0 until sa.length()) {
                val x = sa.getJSONObject(i)
                val st = x.getInt("s")
                val en = x.getInt("e")
                val d = x.getInt("d")
                if (st < 0 || st > 1439 || en < 0 || en > 1439 || d < 1 || d > 127) return "Backup file is damaged"
                list.add(Schedule(nextId(), st, en, d))
            }
            val delay = o.optInt("delay", delayHours()).coerceIn(1, 72)
            setBlocked(b)
            setWhite(w)
            saveSchedules(list)
            setDelayEnabled(o.optBoolean("delayEnabled", true))
            setDelayHours("all", delay)
            setProtect(o.optBoolean("prot", false))
            setDns(o.optBoolean("dns", false))
            setDateLock(o.optBoolean("datelock", false))
            return null
        } catch (e: Exception) {
            return "Backup file is damaged"
        }
    }

    // ---- delayed (loosening) changes ----
    private fun nextId(): Long {
        val n = p().getLong("seq", 0L) + 1
        p().edit().putLong("seq", n).apply()
        return n
    }

    fun pending(): List<Pending> {
        val a = JSONArray(p().getString("pending", "[]"))
        val out = ArrayList<Pending>()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            out.add(Pending(o.getLong("id"), o.getString("t"), o.getString("v"), o.getLong("at")))
        }
        return out
    }

    private fun savePending(l: List<Pending>) {
        val a = JSONArray()
        for (x in l) a.put(JSONObject().put("id", x.id).put("t", x.type).put("v", x.value).put("at", x.applyAt))
        p().edit().putString("pending", a.toString()).apply()
    }

    fun cancelPending(id: Long) {
        savePending(pending().filter { it.id != id })
    }

    private fun execute(type: String, value: String) {
        when (type) {
            "unblock" -> { val s = blocked(); s.remove(value); setBlocked(s) }
            "whitelist" -> { val s = white(); s.add(value); setWhite(s) }
            "delsched" -> saveSchedules(schedules().filter { it.id.toString() != value })
            "dnsoff" -> setDns(false)
            "protoff" -> if (!locked()) setProtect(false)
            "rmpartner" -> clearPartner()
            "unwhite" -> { val s = white(); s.remove(value); setWhite(s) }
            "dateoff" -> setDateLock(false)
            "setdelay" -> {
                val h = value.substringAfter(':').toIntOrNull() ?: 24
                setDelayHours("all", h)
            }
        }
    }

    @Synchronized
    fun applyDue() {
        val list = pending()
        if (list.isEmpty()) return
        val n = now()
        val keep = ArrayList<Pending>()
        for (x in list) {
            if (x.applyAt <= n) execute(x.type, x.value) else keep.add(x)
        }
        if (keep.size != list.size) savePending(keep)
    }

    @Synchronized
    fun loosen(type: String, value: String, approved: Boolean = false): String {
        if (type == "protoff" && locked()) return "locked"
        val waitMs = delayMs()
        if (approved || !protectOn() || waitMs <= 0L) {
            execute(type, value)
            return "done"
        }
        val l = ArrayList<Pending>(pending())
        if (l.any { it.type == type && it.value == value }) return "exists"
        l.add(Pending(nextId(), type, value, now() + waitMs))
        savePending(l)
        return "queued"
    }
}
