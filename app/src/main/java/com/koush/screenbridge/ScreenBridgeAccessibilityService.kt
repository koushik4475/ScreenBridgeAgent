package com.koush.screenbridge

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject

class ScreenBridgeAccessibilityService : AccessibilityService() {

    private var httpServer: BridgeHttpServer? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        NotificationHelper.ensureChannels(this)
        httpServer = BridgeHttpServer(applicationContext, 8765) { instance }.also { it.start() }
    }

    fun restartHttpServer() {
        httpServer?.restart()
    }

    fun setBridgeEnabled(enabled: Boolean) {
        if (enabled) {
            httpServer?.start()
        } else {
            httpServer?.stop()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Events are available on-demand via rootInActiveWindow
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        httpServer?.shutdown()
        httpServer = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun dumpUiTreeJson(): String {
        val root = rootInActiveWindow ?: return """{"error":"No active window"}"""
        return nodeToJson(root, 0).toString()
    }

    private fun nodeToJson(node: AccessibilityNodeInfo, depth: Int): JSONObject {
        val obj = JSONObject()
        val rect = Rect()
        node.getBoundsInScreen(rect)
        obj.put("class", node.className?.toString() ?: "")
        obj.put("package", node.packageName?.toString() ?: "")
        obj.put("text", node.text?.toString() ?: "")
        obj.put("desc", node.contentDescription?.toString() ?: "")
        obj.put("id", node.viewIdResourceName ?: "")
        obj.put("clickable", node.isClickable)
        obj.put("bounds", "${rect.left},${rect.top},${rect.right},${rect.bottom}")

        if (depth < 24) {
            val children = JSONArray()
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { child ->
                    children.put(nodeToJson(child, depth + 1))
                }
            }
            if (children.length() > 0) {
                obj.put("children", children)
            }
        }
        return obj
    }

    fun performTap(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 50)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    fun performSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.coerceAtLeast(50))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    fun performGlobal(action: String): Boolean {
        val code = when (action) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            else -> return false
        }
        return performGlobalAction(code)
    }

    companion object {
        @Volatile
        var instance: ScreenBridgeAccessibilityService? = null
    }
}
