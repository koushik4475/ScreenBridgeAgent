package com.koush.screenbridge

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class ScreenBridgeAccessibilityService : AccessibilityService() {

    private var httpServer: BridgeHttpServer? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val screenshotExecutor = Executors.newSingleThreadExecutor()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        NotificationHelper.ensureChannels(this)
        httpServer?.shutdown()
        httpServer = BridgeHttpServer(applicationContext, 8765) { instance }.also { it.start() }
        notifyStateChanged()
    }

    fun ensureServerRunning() {
        val server = httpServer
        if (server == null) {
            httpServer = BridgeHttpServer(applicationContext, 8765) { instance }.also { it.start() }
        } else if (PairingManager.getInstance(applicationContext).bridgeEnabled && !server.isRunning()) {
            server.start()
        }
    }

    fun restartHttpServer() {
        httpServer?.restart()
    }

    fun setBridgeEnabled(enabled: Boolean) {
        if (enabled) {
            ensureServerRunning()
            httpServer?.start()
        } else {
            httpServer?.stop()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Events are available on-demand via rootInActiveWindow
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        httpServer?.stop()
        if (instance === this) instance = null
        notifyStateChanged()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        httpServer?.shutdown()
        httpServer = null
        screenshotExecutor.shutdownNow()
        if (instance === this) instance = null
        notifyStateChanged()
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
        if (node.isEditable) obj.put("editable", true)
        if (node.isFocused) obj.put("focused", true)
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

    fun performTypeText(text: String, forcePaste: Boolean, submit: Boolean): JSONObject {
        val result = JSONObject()
        val target = findInputTarget()
        if (target == null) {
            return result.apply {
                put("ok", false)
                put("error", "No active window or focused input target found")
            }
        }

        var ok = false
        var method = "none"

        if (!forcePaste && target.isEditable) {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (ok) method = "set_text"
        }

        if (!ok) {
            val copied = setClipboardTextOnMain(text)
            if (copied) {
                ok = target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                if (!ok) {
                    val root = rootInActiveWindow
                    if (root != null && root != target) {
                        ok = root.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                    }
                }
                method = if (ok) "clipboard_paste" else "clipboard_copied_only"
            }
        }

        var submitted = false
        if (submit && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            submitted = target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }

        return result.apply {
            put("ok", ok)
            put("method", method)
            put("length", text.length)
            put("targetClass", target.className?.toString() ?: "")
            put("editable", target.isEditable)
            if (submit) put("submitted", submitted)
        }
    }

    private fun findInputTarget(): AccessibilityNodeInfo? {
        val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null) return focused
        val root = rootInActiveWindow ?: return null
        return findFirstEditableOrFocused(root, 0) ?: root
    }

    private fun findFirstEditableOrFocused(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
        if (node.isEditable && node.isFocused) return node
        if (depth < 24) {
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                val match = findFirstEditableOrFocused(child, depth + 1)
                if (match != null) return match
            }
        }
        return if (node.isEditable) node else null
    }

    private fun setClipboardTextOnMain(text: String): Boolean {
        val latch = CountDownLatch(1)
        val okRef = AtomicReference(false)
        mainHandler.post {
            try {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("screenbridge", text))
                okRef.set(true)
            } catch (_: Exception) {
                okRef.set(false)
            } finally {
                latch.countDown()
            }
        }
        latch.await(2, TimeUnit.SECONDS)
        return okRef.get()
    }

    sealed class CaptureResult {
        data class Ok(val jpegBytes: ByteArray, val width: Int, val height: Int) : CaptureResult()
        data class Error(val httpStatus: Int, val message: String) : CaptureResult()
    }

    fun captureScreenshot(quality: Int = 75, maxWidth: Int = 1080): CaptureResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return CaptureResult.Error(501, "Screenshot requires Android 11+ (API 30+)")
        }

        val safeQuality = quality.coerceIn(25, 95)
        val safeMaxWidth = maxWidth.coerceIn(240, 2560)
        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<CaptureResult?>(null)

        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            screenshotExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    var hwBitmap: Bitmap? = null
                    var swBitmap: Bitmap? = null
                    var scaledBitmap: Bitmap? = null
                    try {
                        val buffer = screenshot.hardwareBuffer
                        val colorSpace = screenshot.colorSpace
                        try {
                            hwBitmap = Bitmap.wrapHardwareBuffer(buffer, colorSpace)
                        } finally {
                            buffer.close()
                        }
                        if (hwBitmap == null) {
                            resultRef.set(CaptureResult.Error(500, "Failed to wrap screenshot buffer"))
                            return
                        }
                        swBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                        if (swBitmap == null) {
                            resultRef.set(CaptureResult.Error(500, "Failed to copy screenshot bitmap"))
                            return
                        }
                        val outBitmap = if (swBitmap.width > safeMaxWidth) {
                            val ratio = safeMaxWidth.toFloat() / swBitmap.width.toFloat()
                            val targetH = (swBitmap.height * ratio).toInt().coerceAtLeast(1)
                            scaledBitmap = Bitmap.createScaledBitmap(swBitmap, safeMaxWidth, targetH, true)
                            scaledBitmap
                        } else {
                            swBitmap
                        }
                        val baos = ByteArrayOutputStream()
                        outBitmap.compress(Bitmap.CompressFormat.JPEG, safeQuality, baos)
                        resultRef.set(
                            CaptureResult.Ok(
                                jpegBytes = baos.toByteArray(),
                                width = outBitmap.width,
                                height = outBitmap.height
                            )
                        )
                    } catch (e: Exception) {
                        resultRef.set(CaptureResult.Error(500, "Screenshot encoding failed: ${e.message}"))
                    } finally {
                        scaledBitmap?.takeIf { it !== swBitmap }?.recycle()
                        swBitmap?.recycle()
                        hwBitmap?.recycle()
                        latch.countDown()
                    }
                }

                override fun onFailure(errorCode: Int) {
                    val hint = when (errorCode) {
                        ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR -> "internal_error"
                        ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> "no_accessibility_access"
                        ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "rate_limited_too_frequent"
                        ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY -> "invalid_display"
                        else -> "error_$errorCode"
                    }
                    resultRef.set(CaptureResult.Error(503, "takeScreenshot failed ($hint)"))
                    latch.countDown()
                }
            }
        )

        if (!latch.await(6, TimeUnit.SECONDS)) {
            return CaptureResult.Error(504, "Screenshot timed out")
        }
        return resultRef.get() ?: CaptureResult.Error(500, "Empty screenshot result")
    }

    companion object {
        @Volatile
        var instance: ScreenBridgeAccessibilityService? = null

        private val stateListeners = CopyOnWriteArrayList<() -> Unit>()

        fun addStateListener(listener: () -> Unit) {
            stateListeners.add(listener)
        }

        fun removeStateListener(listener: () -> Unit) {
            stateListeners.remove(listener)
        }

        private fun notifyStateChanged() {
            for (l in stateListeners) {
                try { l() } catch (_: Exception) {}
            }
        }

        fun isEnabledInSettings(context: Context): Boolean {
            return try {
                val expected = ComponentName(context, ScreenBridgeAccessibilityService::class.java)
                val enabled = Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ) ?: return false
                val splitter = TextUtils.SimpleStringSplitter(':')
                splitter.setString(enabled)
                while (splitter.hasNext()) {
                    val componentName = ComponentName.unflattenFromString(splitter.next())
                    if (componentName == expected) return true
                }
                false
            } catch (_: Exception) {
                false
            }
        }
    }
}
