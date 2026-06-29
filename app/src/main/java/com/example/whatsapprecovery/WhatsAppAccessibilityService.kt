package com.example.whatsapprecovery

import android.accessibilityservice.AccessibilityService
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class WhatsAppAccessibilityService : AccessibilityService() {

    private val TAG = "AccessibilityService"

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        updateHeartbeat()
        
        // Log event for debugging if service seems idle
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            Log.d("BugTracker", "Accessibility Heartbeat: Window changed")
        }

        if (event == null) return

        val packageName = event.packageName?.toString()
        if (packageName != "com.whatsapp" && packageName != "com.whatsapp.w4b") return

        val rootNode = rootInActiveWindow ?: return
        
        // Try multiple methods to find the chat name
        val chatName = findChatName(rootNode, packageName)

        if (chatName != null && chatName != "WhatsApp" && chatName != "WhatsApp Business") {
            ActiveChatTracker.currentChatName = chatName
            Log.d("BugTracker", "2. Screen Reader sees open chat with: $chatName")
        } else {
            // 👇 وأضف هذا السطر هنا لمعرفة إذا فشل في القراءة 👇
            Log.d("BugTracker", "2. Screen Reader failed or chat closed. Current value is null")
        }

    }

    private fun findChatName(rootNode: AccessibilityNodeInfo, pkg: String): String? {
        // Method 1: Try common View IDs
        val commonIds = listOf(
            "$pkg:id/conversation_contact_name",
            "$pkg:id/action_bar_root",
            "$pkg:id/toolbar"
        )

        for (id in commonIds) {
            val nodes = rootNode.findAccessibilityNodeInfosByViewId(id)
            if (!nodes.isNullOrEmpty()) {
                val text = nodes[0].text?.toString()
                if (!text.isNullOrBlank()) return text
            }
        }

        // Method 2: Recursive search for the first TextView in the top part of the screen (toolbar area)
        return scanForHeaderName(rootNode)
    }

    private fun scanForHeaderName(node: AccessibilityNodeInfo?): String? {
        if (node == null) return null

        // Check if this node itself has text and is likely a header
        if (node.className == "android.widget.TextView" || node.className == "android.widget.EditText") {
            val text = node.text?.toString()
            if (!text.isNullOrBlank() && text != "WhatsApp" && text != "WhatsApp Business") {
                // Usually the chat name is in the upper part of the screen
                val bounds = android.graphics.Rect()
                node.getBoundsInScreen(bounds)
                if (bounds.top < 300) { // Likely header area
                    return text
                }
            }
        }

        // Search children
        for (i in 0 until node.childCount) {
            val result = scanForHeaderName(node.getChild(i))
            if (result != null) return result
        }

        return null
    }

    override fun onInterrupt() {
        Log.e(TAG, "Service Interrupted")
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        Log.d(TAG, "👀 Accessibility Service Connected")
        updateHeartbeat()
    }

    private fun updateHeartbeat() {
        val prefs = getSharedPreferences("ServiceHealth", android.content.Context.MODE_PRIVATE)
        prefs.edit().putLong("last_accessibility_heartbeat", System.currentTimeMillis()).apply()
    }
}