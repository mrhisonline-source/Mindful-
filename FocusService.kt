package com.focuslock.app

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class FocusService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var lastHome = 0L
    private var lastScan = 0L

    private val ticker = object : Runnable {
        override fun run() {
            try {
                enforce(rootInActiveWindow?.packageName?.toString())
            } catch (e: Exception) {
            }
            handler.postDelayed(this, 2000)
        }
    }

    override fun onServiceConnected() {
        Store.init(this)
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        if (e == null) return
        val pkg = e.packageName?.toString() ?: return
        try {
            if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                enforce(pkg)
            } else if (e.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && Policy.isGuarded(pkg)) {
                scanScreen(pkg)
            }
        } catch (ex: Exception) {
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        super.onDestroy()
    }

    private fun enforce(pkg: String?) {
        if (pkg == null) return
        Store.init(this)
        Store.applyDue()
        if (Policy.shouldBlock(this, pkg)) {
            goHome()
            return
        }
        if (Policy.isGuarded(pkg)) scanScreen(pkg)
    }

    private fun scanScreen(pkg: String) {
        if (!Policy.needsScreenScan()) return
        val t = System.currentTimeMillis()
        if (t - lastScan < 300) return
        lastScan = t
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != pkg) return
        val sb = StringBuilder()
        collect(root, sb, 0)
        if (Policy.screenForbidden(this, sb.toString().lowercase())) goHome()
    }

    private fun collect(n: AccessibilityNodeInfo?, sb: StringBuilder, depth: Int) {
        if (n == null || depth > 30 || sb.length > 30000) return
        n.text?.let { sb.append(it).append('\n') }
        n.contentDescription?.let { sb.append(it).append('\n') }
        for (i in 0 until n.childCount) collect(n.getChild(i), sb, depth + 1)
    }

    private fun goHome() {
        val t = System.currentTimeMillis()
        if (t - lastHome < 400) return
        lastHome = t
        performGlobalAction(GLOBAL_ACTION_HOME)
    }
}
