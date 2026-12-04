package com.zenit.chatapex

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.ByteArrayOutputStream

class ApexAccessibilityService : AccessibilityService() {

    enum class TaskType {
        NONE,
        WHATSAPP_SEND,
        YOUTUBE_PLAY,
        PLAY_STORE_INSTALL,
        BLOCK_NUMBER,
        CROSS_AI_PROMPT,
        GOOGLE_FLOW_PROMPT,
        FORCE_STOP_APP
    }

    data class PendingTask(
        val type: TaskType,
        val payload: String = "",
        val targetPackage: String = "",
        val createdAt: Long = System.currentTimeMillis(),
        var step: Int = 0
    )

    companion object {
        @Volatile
        var instance: ApexAccessibilityService? = null

        fun isServiceEnabled(): Boolean = instance != null
    }

    private val handler = Handler(Looper.getMainLooper())
    private var pendingTask: PendingTask? = null
    private var lastActionTime = 0L

    private var reelScrollActive = false
    private var reelScrollIntervalMs = 12000L
    private val reelScrollRunnable = object : Runnable {
        override fun run() {
            if (!reelScrollActive) return
            swipeReelUp()
            handler.postDelayed(this, reelScrollIntervalMs)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        stopContinuousReelScroll()
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        stopContinuousReelScroll()
        instance = null
        super.onDestroy()
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val task = pendingTask ?: return
        if (System.currentTimeMillis() - task.createdAt > 18_000L) {
            pendingTask = null
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastActionTime < 650L) return

        val pkg = event?.packageName?.toString() ?: rootInActiveWindow?.packageName?.toString() ?: return
        val root = rootInActiveWindow ?: return

        when (task.type) {
            TaskType.WHATSAPP_SEND -> if (pkg == "com.whatsapp" || pkg == "com.whatsapp.w4b") handleWhatsAppSend(root, task)
            TaskType.YOUTUBE_PLAY -> if (pkg == "com.google.android.youtube") handleYouTubePlay(root, task)
            TaskType.PLAY_STORE_INSTALL -> if (pkg == "com.android.vending") handlePlayStoreInstall(root, task)
            TaskType.BLOCK_NUMBER -> if (pkg.contains("dialer") || pkg.contains("contacts") || pkg.contains("telecom") || pkg.contains("phone")) handleBlockNumber(root, task)
            TaskType.CROSS_AI_PROMPT -> if (pkg == task.targetPackage || pkg.contains("bard") || pkg.contains("chatgpt") || pkg.contains("googlequicksearchbox")) handleCrossAiPrompt(root, task)
            TaskType.GOOGLE_FLOW_PROMPT -> if (pkg.contains("chrome") || pkg.contains("browser")) handleGoogleFlowPrompt(root, task)
            TaskType.FORCE_STOP_APP -> if (pkg.contains("settings")) handleForceStopApp(root, task)
            TaskType.NONE -> Unit
        }
    }

    // -------------------------------------------------------------------------
    // Strong Voice Close App / Close All Apps / Force Stop
    // -------------------------------------------------------------------------

    fun closeCurrentApp() {
        performGlobalAction(GLOBAL_ACTION_RECENTS)
        handler.postDelayed({
            val (w, h) = getScreenSize()
            performSwipe(w * 0.5f, h * 0.65f, w * 0.5f, h * 0.14f, 220L)
            handler.postDelayed({
                performGlobalAction(GLOBAL_ACTION_HOME)
            }, 380L)
        }, 450L)
    }

    fun closeAllApps() {
        performGlobalAction(GLOBAL_ACTION_RECENTS)
        handler.postDelayed({
            val root = rootInActiveWindow
            val clearBtn = root?.let {
                findNodeByTextExact(it, listOf("Clear all", "Close all", "Clear", "सब साफ़ करें", "सभी बंद करें"))
                    ?: findNodeContainingText(it, "Clear all")
                    ?: findNodeContainingText(it, "Close all")
            }
            val clickable = clearBtn?.let { findClickableAncestor(it) }
            if (clickable != null) {
                clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            } else {
                // Fallback: swipe current card away and go Home
                val (w, h) = getScreenSize()
                performSwipe(w * 0.5f, h * 0.65f, w * 0.5f, h * 0.14f, 220L)
                handler.postDelayed({ performGlobalAction(GLOBAL_ACTION_HOME) }, 350L)
            }
        }, 520L)
    }

    fun scheduleForceStopApp(appName: String) {
        pendingTask = PendingTask(TaskType.FORCE_STOP_APP, payload = appName)
    }

    private fun handleForceStopApp(root: AccessibilityNodeInfo, task: PendingTask) {
        if (task.step == 0) {
            val stopBtn = findNodeByTextExact(root, listOf("Force stop", "जबरदस्ती रोकें", "Stop"))
                ?: findNodeContainingText(root, "Force stop")
            val clickable = stopBtn?.let { findClickableAncestor(it) }
            if (clickable != null && clickable.isEnabled) {
                lastActionTime = System.currentTimeMillis()
                task.step = 1
                clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
        } else if (task.step == 1) {
            val confirmBtn = findNodeByTextExact(root, listOf("OK", "Force stop", "ठीक है", "Confirm"))
            val clickable = confirmBtn?.let { findClickableAncestor(it) }
            if (clickable != null) {
                lastActionTime = System.currentTimeMillis()
                clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                pendingTask = null
                handler.postDelayed({ performGlobalAction(GLOBAL_ACTION_HOME) }, 400L)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Instant Live Screen Share Capture (Android 11+)
    // -------------------------------------------------------------------------

    fun captureScreenBase64(callback: (String?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            callback(null)
            return
        }
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        try {
                            val hwBitmap = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                            screenshot.hardwareBuffer.close()
                            if (hwBitmap == null) { callback(null); return }
                            val swBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                            hwBitmap.recycle()

                            val scale = minOf(1f, 960f / maxOf(swBitmap.width, swBitmap.height))
                            val resized = if (scale < 1f) {
                                Bitmap.createScaledBitmap(
                                    swBitmap,
                                    (swBitmap.width * scale).toInt().coerceAtLeast(1),
                                    (swBitmap.height * scale).toInt().coerceAtLeast(1),
                                    true
                                ).also { swBitmap.recycle() }
                            } else swBitmap

                            val baos = ByteArrayOutputStream()
                            resized.compress(Bitmap.CompressFormat.JPEG, 70, baos)
                            resized.recycle()
                            callback(Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP))
                        } catch (_: Exception) {
                            callback(null)
                        }
                    }

                    override fun onFailure(errorCode: Int) { callback(null) }
                }
            )
        } catch (_: Exception) {
            callback(null)
        }
    }

    // -------------------------------------------------------------------------
    // Task Schedulers & Automation Handlers
    // -------------------------------------------------------------------------

    fun scheduleWhatsAppSend(message: String) { pendingTask = PendingTask(TaskType.WHATSAPP_SEND, payload = message) }
    fun scheduleYouTubePlay(query: String) { pendingTask = PendingTask(TaskType.YOUTUBE_PLAY, payload = query) }
    fun schedulePlayStoreInstall(appName: String) { pendingTask = PendingTask(TaskType.PLAY_STORE_INSTALL, payload = appName) }
    fun scheduleBlockNumber(number: String) { pendingTask = PendingTask(TaskType.BLOCK_NUMBER, payload = number) }
    fun scheduleCrossAiPrompt(targetPackage: String, prompt: String) { pendingTask = PendingTask(TaskType.CROSS_AI_PROMPT, payload = prompt, targetPackage = targetPackage) }
    fun scheduleGoogleFlowPrompt(prompt: String) { pendingTask = PendingTask(TaskType.GOOGLE_FLOW_PROMPT, payload = prompt) }

    private fun handleWhatsAppSend(root: AccessibilityNodeInfo, task: PendingTask) {
        val sendBtn = findNodeByViewId(root, "com.whatsapp:id/send")
            ?: findNodeByViewId(root, "com.whatsapp.w4b:id/send")
            ?: findNodeByContentDescription(root, listOf("Send", "भेजें"))
        if (sendBtn != null && sendBtn.isClickable) {
            lastActionTime = System.currentTimeMillis()
            sendBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            pendingTask = null
            return
        }
        if (task.payload.isNotBlank() && task.step == 0) {
            val entry = findNodeByViewId(root, "com.whatsapp:id/entry")
                ?: findNodeByViewId(root, "com.whatsapp.w4b:id/entry")
                ?: findFirstEditable(root)
            if (entry != null) {
                lastActionTime = System.currentTimeMillis()
                task.step = 1
                setNodeText(entry, task.payload)
            }
        }
    }

    private fun handleYouTubePlay(root: AccessibilityNodeInfo, task: PendingTask) {
        if (task.step > 0) return
        val resultsNode = findNodeByViewId(root, "com.google.android.youtube:id/results")
        if (resultsNode != null && resultsNode.childCount > 0) {
            for (i in 0 until resultsNode.childCount) {
                val child = resultsNode.getChild(i) ?: continue
                val desc = child.contentDescription?.toString() ?: ""
                if (child.isClickable && desc.length > 12 && !desc.contains("Ad", ignoreCase = true)) {
                    lastActionTime = System.currentTimeMillis()
                    task.step = 1
                    child.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    pendingTask = null
                    return
                }
            }
        }
        if (System.currentTimeMillis() - task.createdAt > 2000L) {
            lastActionTime = System.currentTimeMillis()
            task.step = 1
            val (w, h) = getScreenSize()
            performTap(w * 0.5f, h * 0.30f)
            pendingTask = null
        }
    }

    private fun handlePlayStoreInstall(root: AccessibilityNodeInfo, task: PendingTask) {
        val installBtn = findNodeByTextExact(root, listOf("Install", "इंस्टॉल करें", "Download"))
        if (installBtn != null) {
            val clickable = findClickableAncestor(installBtn)
            if (clickable != null) {
                lastActionTime = System.currentTimeMillis()
                clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                pendingTask = null
                return
            }
        }
        if (task.step == 0 && System.currentTimeMillis() - task.createdAt > 1600L) {
            val appMatch = if (task.payload.isNotBlank()) findNodeContainingText(root, task.payload) else null
            val clickable = appMatch?.let { findClickableAncestor(it) }
            if (clickable != null) {
                lastActionTime = System.currentTimeMillis()
                task.step = 1
                clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
        }
    }

    private fun handleBlockNumber(root: AccessibilityNodeInfo, task: PendingTask) {
        if (task.step >= 1) {
            val confirmBtn = findNodeByTextExact(root, listOf("Block", "ब्लॉक करें", "OK", "Confirm"))
            val clickable = confirmBtn?.let { findClickableAncestor(it) }
            if (clickable != null) {
                lastActionTime = System.currentTimeMillis()
                clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                pendingTask = null
                return
            }
        }
        val blockOption = findNodeContainingText(root, "Block/report")
            ?: findNodeContainingText(root, "Block number")
            ?: findNodeByTextExact(root, listOf("Block", "ब्लॉक करें"))
        if (blockOption != null) {
            val clickable = findClickableAncestor(blockOption)
            if (clickable != null) {
                lastActionTime = System.currentTimeMillis()
                task.step = 1
                clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                return
            }
        }
        if (task.step == 0) {
            val moreBtn = findNodeByContentDescription(root, listOf("More options", "More", "अधिक विकल्प"))
            if (moreBtn != null && moreBtn.isClickable) {
                lastActionTime = System.currentTimeMillis()
                moreBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
        }
    }

    private fun handleCrossAiPrompt(root: AccessibilityNodeInfo, task: PendingTask) {
        if (task.step == 0) {
            val input = findFirstEditable(root)
            if (input != null) {
                lastActionTime = System.currentTimeMillis()
                task.step = 1
                input.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                input.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                setNodeText(input, task.payload)
                return
            }
        } else if (task.step == 1) {
            val sendBtn = findNodeByContentDescription(root, listOf("Send", "Send prompt", "Submit", "भेजें", "Send message"))
                ?: findNodeByTextExact(root, listOf("Send", "Submit"))
            val clickable = sendBtn?.let { findClickableAncestor(it) }
            if (clickable != null) {
                lastActionTime = System.currentTimeMillis()
                clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                pendingTask = null
            }
        }
    }

    private fun handleGoogleFlowPrompt(root: AccessibilityNodeInfo, task: PendingTask) {
        if (task.payload.isBlank()) { pendingTask = null; return }
        if (task.step == 0 && System.currentTimeMillis() - task.createdAt > 2800L) {
            val input = findFirstEditable(root)
            if (input != null) {
                lastActionTime = System.currentTimeMillis()
                task.step = 1
                input.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                setNodeText(input, task.payload)
                pendingTask = null
            }
        }
    }

    // -------------------------------------------------------------------------
    // Direct OS Primitives
    // -------------------------------------------------------------------------

    fun performTap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, 60L)).build(), null, null)
    }

    fun performSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 280L) {
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(80L, 2000L))).build(), null, null)
    }

    fun swipeReelUp() {
        val (w, h) = getScreenSize()
        performSwipe(w * 0.5f, h * 0.78f, w * 0.5f, h * 0.22f, 240L)
    }

    fun startContinuousReelScroll(intervalSec: Int = 12) {
        reelScrollIntervalMs = (intervalSec.coerceIn(4, 120) * 1000L)
        reelScrollActive = true
        handler.removeCallbacks(reelScrollRunnable)
        handler.postDelayed(reelScrollRunnable, 2000L)
    }

    fun stopContinuousReelScroll() {
        reelScrollActive = false
        handler.removeCallbacks(reelScrollRunnable)
    }

    fun typeTextInFocusedField(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFirstEditable(root) ?: return false
        return setNodeText(focused, text)
    }

    fun performGlobal(actionName: String): Boolean {
        val code = when (actionName.uppercase().trim()) {
            "HOME" -> GLOBAL_ACTION_HOME
            "BACK" -> GLOBAL_ACTION_BACK
            "RECENTS" -> GLOBAL_ACTION_RECENTS
            "NOTIFICATIONS" -> GLOBAL_ACTION_NOTIFICATIONS
            "QUICK_SETTINGS" -> GLOBAL_ACTION_QUICK_SETTINGS
            "POWER_DIALOG" -> GLOBAL_ACTION_POWER_DIALOG
            "LOCK_SCREEN" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_LOCK_SCREEN else return false
            "TAKE_SCREENSHOT" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_TAKE_SCREENSHOT else return false
            else -> return false
        }
        return performGlobalAction(code)
    }

    private fun setNodeText(node: AccessibilityNodeInfo, text: String): Boolean {
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (!ok) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("ChatApex", text))
            return node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }
        return true
    }

    private fun findNodeByViewId(root: AccessibilityNodeInfo, viewId: String): AccessibilityNodeInfo? =
        root.findAccessibilityNodeInfosByViewId(viewId)?.firstOrNull()

    private fun findNodeByTextExact(root: AccessibilityNodeInfo, labels: List<String>): AccessibilityNodeInfo? {
        for (label in labels) {
            val matches = root.findAccessibilityNodeInfosByText(label) ?: continue
            for (node in matches) {
                if (node.text?.toString()?.equals(label, ignoreCase = true) == true) return node
            }
        }
        return null
    }

    private fun findNodeContainingText(root: AccessibilityNodeInfo, query: String): AccessibilityNodeInfo? =
        root.findAccessibilityNodeInfosByText(query)?.firstOrNull()

    private fun findNodeByContentDescription(root: AccessibilityNodeInfo, labels: List<String>): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            val desc = cur.contentDescription?.toString()
            if (desc != null && labels.any { desc.contains(it, ignoreCase = true) }) return cur
            for (i in 0 until cur.childCount) cur.getChild(i)?.let { queue.add(it) }
        }
        return null
    }

    private fun findFirstEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            val cls = cur.className?.toString() ?: ""
            if (cur.isEditable || cls.contains("EditText", ignoreCase = true)) return cur
            for (i in 0 until cur.childCount) cur.getChild(i)?.let { queue.add(it) }
        }
        return null
    }

    private fun findClickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur.isClickable) return cur
            cur = cur.parent
            depth++
        }
        return node
    }

    @Suppress("DEPRECATION")
    private fun getScreenSize(): Pair<Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            Pair(bounds.width(), bounds.height())
        } else {
            val dm = DisplayMetrics()
            wm.defaultDisplay.getRealMetrics(dm)
            Pair(dm.widthPixels, dm.heightPixels)
        }
    }
}
