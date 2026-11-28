package com.salgarellius.celphoneoff

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay

/**
 * Lets the app use WhatsApp's screen like a person would: find the message box,
 * type, and press Send. Only used when a reply arrives from the Nokia.
 */
class WaAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        instance = this
        RelayLog.add("Accessibility connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun root(): AccessibilityNodeInfo? = try { rootInActiveWindow } catch (_: Exception) { null }

    /** Polls the screen until [find] returns a node, or gives up after [timeoutMs]. */
    suspend fun waitFor(timeoutMs: Long, find: (AccessibilityNodeInfo) -> AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            root()?.let { r -> find(r)?.let { return it } }
            delay(300)
        }
        return null
    }

    fun byIds(root: AccessibilityNodeInfo, ids: List<String>): AccessibilityNodeInfo? {
        for (id in ids) {
            val found = root.findAccessibilityNodeInfosByViewId(id)
            if (!found.isNullOrEmpty()) return found[0]
        }
        return null
    }

    fun search(root: AccessibilityNodeInfo, depth: Int = 0, test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (test(root)) return root
        if (depth > 40) return null
        for (i in 0 until root.childCount) {
            val child = root.getChild(i) ?: continue
            search(child, depth + 1, test)?.let { return it }
        }
        return null
    }

    fun byDescription(root: AccessibilityNodeInfo, words: List<String>): AccessibilityNodeInfo? =
        search(root) { n -> val d = n.contentDescription?.toString() ?: ""; words.any { d.equals(it, true) } }

    fun byExactText(root: AccessibilityNodeInfo, text: String): AccessibilityNodeInfo? =
        search(root) { n -> !n.isEditable && n.text?.toString()?.trim()?.equals(text.trim(), true) == true }

    fun firstEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? = search(root) { it.isEditable }

    fun click(node: AccessibilityNodeInfo): Boolean {
        var n: AccessibilityNodeInfo? = node
        while (n != null) {
            if (n.isClickable && n.isEnabled) return n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            n = n.parent
        }
        return false
    }

    fun setText(node: AccessibilityNodeInfo, text: String): Boolean {
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /** Leaves WhatsApp and turns the screen back off. */
    suspend fun finishAndSleep() {
        delay(1500)
        performGlobalAction(GLOBAL_ACTION_HOME)
        delay(700)
        if (Build.VERSION.SDK_INT >= 28) performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
    }

    companion object {
        @Volatile
        var instance: WaAccessibilityService? = null
    }
}
