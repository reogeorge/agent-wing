package com.geminiwings.app.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.geminiwings.app.agent.AgentLoop
import com.geminiwings.app.agent.AgentRuntime
import com.geminiwings.app.data.LogLevel
import com.geminiwings.app.data.Prefs
import com.geminiwings.app.data.ScreenObservation
import com.geminiwings.app.data.UiNodeInfo
import com.geminiwings.app.overlay.FloatingOverlayManager
import com.geminiwings.app.voice.VoiceController
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToInt

class WingsAccessibilityService : AccessibilityService() {

    private lateinit var prefs: Prefs
    private lateinit var voiceController: VoiceController
    private lateinit var overlayManager: FloatingOverlayManager
    private lateinit var agentLoop: AgentLoop

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        prefs = Prefs(this)
        voiceController = VoiceController(this)
        overlayManager = FloatingOverlayManager(
            service = this,
            onMicClicked = { agentLoop.startVoiceCommand() },
            onStopClicked = { agentLoop.stop() },
            onConfirmClicked = { approved -> AgentRuntime.submitConfirmation(approved) },
            onDismissClicked = { hideOverlay() }
        )
        agentLoop = AgentLoop(
            service = this,
            voice = voiceController,
            prefs = prefs,
            onStateChanged = { overlayManager.updateState(it) }
        )
        AgentRuntime.setServiceConnected(true)
        AgentRuntime.log(LogLevel.INFO, "Accessibility service connected.")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Observations are captured on demand by AgentLoop.
    }

    override fun onInterrupt() {
        if (::agentLoop.isInitialized) {
            agentLoop.stop()
        }
    }

    override fun onDestroy() {
        if (::agentLoop.isInitialized) agentLoop.release()
        if (::overlayManager.isInitialized) overlayManager.hide()
        if (::voiceController.isInitialized) voiceController.release()
        AgentRuntime.setServiceConnected(false)
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    fun showOverlay() {
        if (!::overlayManager.isInitialized) return
        overlayManager.show()
        AgentRuntime.setOverlayVisible(true)
    }

    fun hideOverlay() {
        if (!::overlayManager.isInitialized) return
        overlayManager.hide()
        AgentRuntime.setOverlayVisible(false)
    }

    fun toggleOverlay(): Boolean {
        if (!::overlayManager.isInitialized) return false
        return if (overlayManager.isVisible()) {
            hideOverlay()
            false
        } else {
            showOverlay()
            true
        }
    }

    fun runTextCommand(command: String) {
        if (!::agentLoop.isInitialized) return
        showOverlay()
        agentLoop.startTextCommand(command)
    }

    fun stopAgent() {
        if (!::agentLoop.isInitialized) return
        agentLoop.stop()
    }

    suspend fun observeScreen(includeScreenshot: Boolean): ScreenObservation {
        val metrics = resources.displayMetrics
        val screenW = metrics.widthPixels
        val screenH = metrics.heightPixels

        val nodes = linkedMapOf<Int, UiNodeInfo>()
        val treeBuilder = StringBuilder()
        var pkgName = ""

        val root = rootInActiveWindow
        if (root != null) {
            pkgName = root.packageName?.toString().orEmpty()
            var nextId = 1
            collectNodes(
                node = root,
                depth = 0,
                maxDepth = 30,
                maxNodes = 150,
                screenW = screenW,
                screenH = screenH,
                outNodes = nodes,
                outLines = treeBuilder,
                nextIdProvider = { nextId++ }
            )
        }

        val screenshotBase64 = if (includeScreenshot) captureScreenshotBase64() else null

        return ScreenObservation(
            packageName = pkgName.ifBlank { "unknown" },
            screenWidth = screenW,
            screenHeight = screenH,
            uiTreeText = treeBuilder.toString().trim(),
            nodes = nodes,
            screenshotBase64 = screenshotBase64
        )
    }

    private fun collectNodes(
        node: AccessibilityNodeInfo?,
        depth: Int,
        maxDepth: Int,
        maxNodes: Int,
        screenW: Int,
        screenH: Int,
        outNodes: MutableMap<Int, UiNodeInfo>,
        outLines: StringBuilder,
        nextIdProvider: () -> Int
    ) {
        if (node == null || depth > maxDepth || outNodes.size >= maxNodes) return
        if (!node.isVisibleToUser) return

        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        val intersectsScreen = bounds.width() > 0 &&
            bounds.height() > 0 &&
            bounds.right > 0 &&
            bounds.bottom > 0 &&
            bounds.left < screenW &&
            bounds.top < screenH

        val text = node.text?.toString()?.replace('\n', ' ')?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.replace('\n', ' ')?.trim().orEmpty()
        val isInteractive = node.isClickable || node.isEditable || node.isScrollable || node.isCheckable

        if (intersectsScreen && (isInteractive || text.isNotEmpty() || desc.isNotEmpty())) {
            val id = nextIdProvider()
            val simpleClass = node.className?.toString()?.substringAfterLast('.') ?: "View"
            val info = UiNodeInfo(
                id = id,
                text = text.take(100),
                contentDesc = desc.take(100),
                className = simpleClass,
                bounds = Rect(bounds),
                clickable = node.isClickable,
                editable = node.isEditable,
                scrollable = node.isScrollable,
                checkable = node.isCheckable,
                checked = node.isChecked
            )
            outNodes[id] = info

            val flags = buildList {
                if (info.clickable) add("click")
                if (info.editable) add("edit")
                if (info.scrollable) add("scroll")
                if (info.checkable) add(if (info.checked) "checked" else "unchecked")
            }.joinToString(",")

            val labelPart = if (info.label.isNotEmpty()) " \"${info.label}\"" else ""
            val flagPart = if (flags.isNotEmpty()) " {$flags}" else ""
            outLines.appendLine(
                "[$id] $simpleClass$labelPart$flagPart @(${bounds.centerX()},${bounds.centerY()})"
            )
        }

        val childCount = node.childCount
        for (i in 0 until childCount) {
            if (outNodes.size >= maxNodes) break
            collectNodes(
                node = node.getChild(i),
                depth = depth + 1,
                maxDepth = maxDepth,
                maxNodes = maxNodes,
                screenW = screenW,
                screenH = screenH,
                outNodes = outNodes,
                outLines = outLines,
                nextIdProvider = nextIdProvider
            )
        }
    }

    private suspend fun captureScreenshotBase64(): String? {
        overlayManager.setTemporarilyHidden(true)
        delay(80L)
        return try {
            withTimeoutOrNull(3_000L) {
                suspendCancellableCoroutine<String?> { cont ->
                    takeScreenshot(
                        Display.DEFAULT_DISPLAY,
                        mainExecutor,
                        object : TakeScreenshotCallback {
                            override fun onSuccess(screenshot: ScreenshotResult) {
                                val encoded = runCatching {
                                    val buffer = screenshot.hardwareBuffer
                                    try {
                                        val hwBitmap = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                                            ?: return@runCatching null
                                        val swBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                                        hwBitmap.recycle()

                                        val scaled = scaleDownBitmap(swBitmap, maxDim = 720)
                                        if (scaled !== swBitmap) {
                                            swBitmap.recycle()
                                        }

                                        val baos = ByteArrayOutputStream()
                                        scaled.compress(Bitmap.CompressFormat.JPEG, 70, baos)
                                        scaled.recycle()
                                        Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                                    } finally {
                                        buffer.close()
                                    }
                                }.getOrNull()

                                if (cont.isActive) {
                                    cont.resume(encoded)
                                }
                            }

                            override fun onFailure(errorCode: Int) {
                                AgentRuntime.log(LogLevel.WARN, "Screenshot failed (code $errorCode)")
                                if (cont.isActive) {
                                    cont.resume(null)
                                }
                            }
                        }
                    )
                }
            }
        } catch (e: Exception) {
            AgentRuntime.log(LogLevel.WARN, "Screenshot error: ${e.message}")
            null
        } finally {
            overlayManager.setTemporarilyHidden(false)
        }
    }

    private fun scaleDownBitmap(bitmap: Bitmap, maxDim: Int): Bitmap {
        val longest = max(bitmap.width, bitmap.height)
        if (longest <= maxDim) return bitmap
        val ratio = maxDim.toFloat() / longest.toFloat()
        val newW = (bitmap.width * ratio).roundToInt().coerceAtLeast(1)
        val newH = (bitmap.height * ratio).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, newW, newH, true)
    }

    suspend fun tap(x: Float, y: Float): Boolean {
        val (cx, cy) = clampCoords(x, y)
        val path = Path().apply { moveTo(cx, cy) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        return dispatchGestureSuspend(GestureDescription.Builder().addStroke(stroke).build())
    }

    suspend fun longPress(x: Float, y: Float): Boolean {
        val (cx, cy) = clampCoords(x, y)
        val path = Path().apply { moveTo(cx, cy) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 650L)
        return dispatchGestureSuspend(GestureDescription.Builder().addStroke(stroke).build())
    }

    suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        val (sx, sy) = clampCoords(x1, y1)
        val (ex, ey) = clampCoords(x2, y2)
        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(100L, 1_500L))
        return dispatchGestureSuspend(GestureDescription.Builder().addStroke(stroke).build())
    }

    private suspend fun dispatchGestureSuspend(gesture: GestureDescription): Boolean {
        overlayManager.setTemporarilyHidden(true)
        delay(50L)
        return try {
            withTimeoutOrNull(3_000L) {
                suspendCancellableCoroutine<Boolean> { cont ->
                    val dispatched = dispatchGesture(
                        gesture,
                        object : GestureResultCallback() {
                            override fun onCompleted(gestureDescription: GestureDescription?) {
                                if (cont.isActive) cont.resume(true)
                            }

                            override fun onCancelled(gestureDescription: GestureDescription?) {
                                if (cont.isActive) cont.resume(false)
                            }
                        },
                        null
                    )
                    if (!dispatched && cont.isActive) {
                        cont.resume(false)
                    }
                }
            } ?: false
        } finally {
            overlayManager.setTemporarilyHidden(false)
        }
    }

    suspend fun typeText(text: String, targetNode: UiNodeInfo?, pressEnter: Boolean): String {
        if (targetNode != null) {
            tap(targetNode.bounds.centerX().toFloat(), targetNode.bounds.centerY().toFloat())
            delay(250L)
        }

        val root = rootInActiveWindow
        val focused = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: targetNode?.let { findEditableNear(root, it.bounds) }
            ?: findFirstEditable(root)

        var typed = false
        if (focused != null) {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            typed = focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

            if (!typed) {
                // Fallback for WebViews/Flutter fields that ignore ACTION_SET_TEXT.
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("GeminiWings", text))
                delay(80L)
                typed = focused.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            }

            if (typed && pressEnter) {
                delay(150L)
                focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }
        }

        return if (typed) {
            "Typed \"$text\"${if (pressEnter) " and pressed Enter" else ""}."
        } else {
            "Failed to type text: no focused editable field found."
        }
    }

    private fun findEditableNear(root: AccessibilityNodeInfo?, targetBounds: Rect): AccessibilityNodeInfo? {
        if (root == null) return null
        val rect = Rect()
        root.getBoundsInScreen(rect)
        if (root.isEditable && Rect.intersects(rect, targetBounds)) return root
        for (i in 0 until root.childCount) {
            val found = findEditableNear(root.getChild(i), targetBounds)
            if (found != null) return found
        }
        return null
    }

    private fun findFirstEditable(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null) return null
        if (root.isEditable && root.isVisibleToUser) return root
        for (i in 0 until root.childCount) {
            val found = findFirstEditable(root.getChild(i))
            if (found != null) return found
        }
        return null
    }

    fun pressKey(key: String): Boolean {
        return when (key.lowercase().trim()) {
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "enter" -> {
                val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                focused?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                    ?: false
            }
            else -> false
        }
    }

    fun openApp(query: String): String {
        val clean = query.trim().lowercase()
        if (clean.isEmpty()) return "Error: empty app name."

        val pm = packageManager
        // Fast path: exact package name.
        pm.getLaunchIntentForPackage(query.trim())?.let { intent ->
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            return "Opened app '$query'."
        }

        val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolveInfos = pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_ALL)

        var exactMatch: String? = null
        var partialMatch: String? = null
        var matchedLabel = query

        for (info in resolveInfos) {
            val pkg = info.activityInfo.packageName
            val label = info.loadLabel(pm).toString()
            val labelLower = label.lowercase()
            if (labelLower == clean || pkg.lowercase() == clean) {
                exactMatch = pkg
                matchedLabel = label
                break
            }
            if (partialMatch == null && (labelLower.contains(clean) || pkg.lowercase().contains(clean))) {
                partialMatch = pkg
                matchedLabel = label
            }
        }

        val targetPkg = exactMatch ?: partialMatch
            ?: return "App \"$query\" not found on this device."

        val launchIntent = pm.getLaunchIntentForPackage(targetPkg)
            ?: return "Could not create launch intent for $matchedLabel ($targetPkg)."
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(launchIntent)
        return "Opened $matchedLabel ($targetPkg)."
    }

    private fun clampCoords(x: Float, y: Float): Pair<Float, Float> {
        val metrics = resources.displayMetrics
        val maxX = (metrics.widthPixels - 1).coerceAtLeast(1).toFloat()
        val maxY = (metrics.heightPixels - 1).coerceAtLeast(1).toFloat()
        return x.coerceIn(0f, maxX) to y.coerceIn(0f, maxY)
    }

    companion object {
        @Volatile
        var instance: WingsAccessibilityService? = null
            private set
    }
}
