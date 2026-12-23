package com.geminiwings.app.agent

import com.geminiwings.app.data.AgentState
import com.geminiwings.app.data.LogEntry
import com.geminiwings.app.data.LogLevel
import com.geminiwings.app.data.Prefs
import com.geminiwings.app.data.ScreenObservation
import com.geminiwings.app.data.VisionMode
import com.geminiwings.app.safety.SafetyGuard
import com.geminiwings.app.service.WingsAccessibilityService
import com.geminiwings.app.voice.VoiceController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AgentRuntime {
    private const val MAX_LOG_ENTRIES = 120

    private val _state = MutableStateFlow<AgentState>(AgentState.Idle)
    val state: StateFlow<AgentState> = _state.asStateFlow()

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    private val _overlayVisible = MutableStateFlow(false)
    val overlayVisible: StateFlow<Boolean> = _overlayVisible.asStateFlow()

    private val _serviceConnected = MutableStateFlow(false)
    val serviceConnected: StateFlow<Boolean> = _serviceConnected.asStateFlow()

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    @Volatile
    private var confirmDeferred: CompletableDeferred<Boolean>? = null

    fun setServiceConnected(connected: Boolean) {
        _serviceConnected.value = connected
        if (!connected) {
            _overlayVisible.value = false
            _state.value = AgentState.Idle
        }
    }

    fun setOverlayVisible(visible: Boolean) {
        _overlayVisible.value = visible
    }

    fun setState(newState: AgentState) {
        _state.value = newState
    }

    fun log(level: LogLevel, message: String) {
        val entry = LogEntry(
            timestamp = timeFormat.format(Date()),
            level = level,
            message = message
        )
        _logs.update { current ->
            (current + entry).takeLast(MAX_LOG_ENTRIES)
        }
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun registerConfirmationWaiter(): CompletableDeferred<Boolean> {
        confirmDeferred?.cancel()
        return CompletableDeferred<Boolean>().also { confirmDeferred = it }
    }

    fun submitConfirmation(approved: Boolean) {
        confirmDeferred?.complete(approved)
    }

    fun clearConfirmationWaiter() {
        confirmDeferred = null
    }
}

class AgentLoop(
    private val service: WingsAccessibilityService,
    private val voice: VoiceController,
    private val prefs: Prefs,
    private val onStateChanged: (AgentState) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val gemini = GeminiClient()
    private var activeJob: Job? = null

    private data class Exchange(
        val modelContent: JSONObject,
        val functionResponseTurn: JSONObject
    )

    fun startVoiceCommand() {
        if (activeJob?.isActive == true) {
            stop()
            return
        }

        activeJob = scope.launch {
            try {
                updateState(AgentState.Listening)
                AgentRuntime.log(LogLevel.INFO, "Listening for voice command…")
                val heard = voice.listenOnce("What would you like me to do?")
                val command = heard.getOrElse { err ->
                    val msg = err.message ?: "Voice input failed"
                    AgentRuntime.log(LogLevel.WARN, msg)
                    updateState(AgentState.Error(msg))
                    return@launch
                }
                AgentRuntime.log(LogLevel.INFO, "You said: \"$command\"")
                runTaskInternal(command)
            } catch (e: CancellationException) {
                AgentRuntime.log(LogLevel.INFO, "Task cancelled.")
                updateState(AgentState.Idle)
                throw e
            } catch (e: Exception) {
                val msg = e.message ?: "Unexpected error"
                AgentRuntime.log(LogLevel.ERROR, msg)
                updateState(AgentState.Error(msg.take(80)))
            }
        }
    }

    fun startTextCommand(command: String) {
        val clean = command.trim()
        if (clean.isEmpty()) return
        stop()

        activeJob = scope.launch {
            try {
                AgentRuntime.log(LogLevel.INFO, "Command: \"$clean\"")
                runTaskInternal(clean)
            } catch (e: CancellationException) {
                AgentRuntime.log(LogLevel.INFO, "Task cancelled.")
                updateState(AgentState.Idle)
                throw e
            } catch (e: Exception) {
                val msg = e.message ?: "Unexpected error"
                AgentRuntime.log(LogLevel.ERROR, msg)
                updateState(AgentState.Error(msg.take(80)))
            }
        }
    }

    fun stop() {
        val job = activeJob
        activeJob = null
        job?.cancel()
        voice.stopSpeaking()
        scope.launch { voice.cancelListening() }
        AgentRuntime.submitConfirmation(false)
        AgentRuntime.clearConfirmationWaiter()
        updateState(AgentState.Idle)
    }

    fun release() {
        stop()
    }

    private suspend fun runTaskInternal(goal: String) {
        val apiKey = prefs.apiKey
        if (apiKey.isBlank()) {
            val msg = "Add your Gemini API key in the app first."
            AgentRuntime.log(LogLevel.ERROR, msg)
            updateState(AgentState.Error(msg))
            speakIfEnabled(msg)
            return
        }

        val model = prefs.model
        val maxSteps = prefs.maxSteps
        val blockedKeywords = prefs.blockedPackageKeywords()
        val systemPrompt = buildSystemPrompt(goal)

        val history = mutableListOf<Exchange>()
        var forceScreenshotNext = false
        var lastHash: Int? = null
        var stuckCount = 0

        // Capture initial observation (always include screenshot unless TREE_ONLY).
        var observation = captureObservation(
            step = 1,
            forceScreenshot = prefs.visionMode != VisionMode.TREE_ONLY,
            stuckCount = 0
        )

        val openingObservationText = formatObservation(step = 1, maxSteps = maxSteps, obs = observation, stuckCount = 0)
        val initialUserTurn = buildUserTurn(openingObservationText, observation.screenshotBase64)

        for (step in 1..maxSteps) {
            if (SafetyGuard.isBlockedPackage(observation.packageName, blockedKeywords)) {
                val msg = "Paused: blocked sensitive app (${observation.packageName})"
                AgentRuntime.log(LogLevel.WARN, msg)
                updateState(AgentState.Error(msg))
                speakIfEnabled("Paused because a protected app is open.")
                return
            }

            updateState(AgentState.Running(step, maxSteps, "Thinking…"))

            val contents = buildRequestContents(initialUserTurn, history)
            val reply = gemini.generateNextAction(apiKey, model, systemPrompt, contents)
                .getOrElse { err ->
                    val msg = err.message ?: "Gemini request failed"
                    AgentRuntime.log(LogLevel.ERROR, msg)
                    updateState(AgentState.Error(msg.take(90)))
                    return
                }

            val fnCall = reply.functionCall
            if (fnCall == null) {
                val text = reply.text?.trim().orEmpty().ifBlank { "I wasn't sure what to do next." }
                AgentRuntime.log(LogLevel.INFO, "Gemini: $text")
                updateState(AgentState.Idle)
                speakIfEnabled(text)
                return
            }

            val actionName = fnCall.name
            val args = fnCall.args
            AgentRuntime.log(LogLevel.ACTION, "[$step] $actionName(${args})")
            updateState(AgentState.Running(step, maxSteps, shortActionLabel(actionName, args)))

            val (actionResultText, shouldFinish) = executeAction(
                name = actionName,
                args = args,
                observation = observation
            ) {
                forceScreenshotNext = true
            }

            if (shouldFinish) {
                AgentRuntime.log(LogLevel.INFO, "Done: $actionResultText")
                updateState(AgentState.Idle)
                speakIfEnabled(actionResultText)
                return
            }

            // Wait for UI to settle after UI-modifying actions.
            val settleMs = when (actionName) {
                "open_app" -> 1_400L
                "request_screenshot", "ask_user", "confirm_action", "wait" -> 250L
                else -> 1_000L
            }
            delay(settleMs)

            // Check if screen changed for loop detection.
            val nextObsRaw = captureObservation(
                step = step + 1,
                forceScreenshot = forceScreenshotNext,
                stuckCount = stuckCount
            )
            val nextHash = nextObsRaw.stateHash
            if (nextHash == lastHash && actionName !in setOf("wait", "ask_user", "request_screenshot")) {
                stuckCount++
            } else {
                stuckCount = 0
            }
            lastHash = nextHash

            // If we just hit 3 identical states and didn't capture a screenshot yet, grab one now.
            observation = if (
                stuckCount >= 3 &&
                nextObsRaw.screenshotBase64 == null &&
                prefs.visionMode != VisionMode.TREE_ONLY
            ) {
                AgentRuntime.log(LogLevel.WARN, "Screen unchanged x$stuckCount — attaching screenshot.")
                captureObservation(step = step + 1, forceScreenshot = true, stuckCount = stuckCount)
            } else {
                nextObsRaw
            }
            forceScreenshotNext = false

            val obsText = formatObservation(step = step + 1, maxSteps = maxSteps, obs = observation, stuckCount = stuckCount)
            val fnResponseTurn = buildFunctionResponseTurn(
                functionName = actionName,
                resultText = actionResultText,
                nextObservationText = obsText,
                screenshotBase64 = observation.screenshotBase64
            )

            history.add(
                Exchange(
                    modelContent = reply.rawModelContent,
                    functionResponseTurn = fnResponseTurn
                )
            )
            trimHistory(history)
        }

        val limitMsg = "Stopped after reaching the $maxSteps-step limit."
        AgentRuntime.log(LogLevel.WARN, limitMsg)
        updateState(AgentState.Error(limitMsg))
        speakIfEnabled(limitMsg)
    }

    private suspend fun executeAction(
        name: String,
        args: JSONObject,
        observation: ScreenObservation,
        requestScreenshotFlag: () -> Unit
    ): Pair<String, Boolean> {
        return when (name) {
            "tap_node" -> {
                val nodeId = args.optInt("node_id", -1)
                val node = observation.nodes[nodeId]
                    ?: return "Error: node_id $nodeId not found in current UI tree." to false

                val label = node.label.ifBlank { node.className }
                if (SafetyGuard.requiresConfirmation(label)) {
                    val approved = askForConfirmation("Tap \"$label\"?")
                    if (!approved) {
                        return "Cancelled by user before tapping \"$label\"." to false
                    }
                }

                val cx = node.bounds.centerX().toFloat()
                val cy = node.bounds.centerY().toFloat()
                val ok = service.tap(cx, cy)
                (if (ok) "Tapped node [$nodeId] \"$label\" at (${cx.toInt()}, ${cy.toInt()})." else "Failed to tap node [$nodeId].") to false
            }

            "tap_xy" -> {
                val x = args.optDouble("x", -1.0).toFloat()
                val y = args.optDouble("y", -1.0).toFloat()
                if (x < 0 || y < 0) return "Error: invalid coordinates ($x, $y)." to false
                val ok = service.tap(x, y)
                (if (ok) "Tapped (${x.toInt()}, ${y.toInt()})." else "Failed to tap (${x.toInt()}, ${y.toInt()}).") to false
            }

            "long_press" -> {
                val x = args.optDouble("x", -1.0).toFloat()
                val y = args.optDouble("y", -1.0).toFloat()
                if (x < 0 || y < 0) return "Error: invalid coordinates ($x, $y)." to false
                val ok = service.longPress(x, y)
                (if (ok) "Long-pressed (${x.toInt()}, ${y.toInt()})." else "Failed to long-press.") to false
            }

            "swipe" -> {
                val x1 = args.optDouble("x1", -1.0).toFloat()
                val y1 = args.optDouble("y1", -1.0).toFloat()
                val x2 = args.optDouble("x2", -1.0).toFloat()
                val y2 = args.optDouble("y2", -1.0).toFloat()
                val duration = args.optLong("duration_ms", 350L).coerceIn(100L, 1_500L)
                val ok = service.swipe(x1, y1, x2, y2, duration)
                (if (ok) "Swiped (${x1.toInt()},${y1.toInt()}) -> (${x2.toInt()},${y2.toInt()})." else "Swipe failed.") to false
            }

            "type_text" -> {
                val text = args.optString("text", "")
                val nodeId = if (args.has("node_id") && !args.isNull("node_id")) args.optInt("node_id", -1) else null
                val pressEnter = args.optBoolean("press_enter", false)
                val targetNode = nodeId?.let { observation.nodes[it] }
                service.typeText(text, targetNode, pressEnter) to false
            }

            "press_key" -> {
                val key = args.optString("key", "")
                val ok = service.pressKey(key)
                (if (ok) "Pressed key '$key'." else "Failed to press key '$key'.") to false
            }

            "open_app" -> {
                val appName = args.optString("name", "")
                val blocked = prefs.blockedPackageKeywords()
                if (SafetyGuard.isBlockedPackage(appName, blocked)) {
                    return "Blocked: refusing to open protected app \"$appName\"." to false
                }
                val result = service.openApp(appName)
                result to false
            }

            "request_screenshot" -> {
                requestScreenshotFlag()
                "Screenshot requested for next observation." to false
            }

            "wait" -> {
                val seconds = args.optDouble("seconds", 1.0).coerceIn(0.5, 5.0)
                delay((seconds * 1_000L).toLong())
                "Waited $seconds seconds." to false
            }

            "ask_user" -> {
                val question = args.optString("question", "What would you like me to do?")
                AgentRuntime.log(LogLevel.INFO, "Asking user: $question")
                voice.speakAndWait(question)
                updateState(AgentState.Listening)
                val reply = voice.listenOnce(question).getOrElse {
                    return "Could not hear user reply: ${it.message}" to false
                }
                AgentRuntime.log(LogLevel.INFO, "User replied: \"$reply\"")
                "User replied: $reply" to false
            }

            "confirm_action" -> {
                val summary = args.optString("summary", "Confirm this action?")
                val approved = askForConfirmation(summary)
                (if (approved) "User confirmed: proceed." else "User denied confirmation: do NOT perform this action.") to false
            }

            "done" -> {
                val summary = args.optString("summary", "Done.")
                summary to true
            }

            else -> "Unknown tool '$name'." to false
        }
    }

    private suspend fun askForConfirmation(summary: String): Boolean {
        AgentRuntime.log(LogLevel.WARN, "Confirmation required: $summary")
        updateState(AgentState.Confirming(summary))

        val waiter = AgentRuntime.registerConfirmationWaiter()
        val voiceJob = scope.launch {
            voice.speakAndWait("$summary. Say yes to confirm or no to cancel.")
            if (waiter.isCompleted) return@launch
            val heard = voice.listenOnce("Say yes or no", timeoutMs = 10_000L).getOrNull()
            val parsed = heard?.let { SafetyGuard.parseConfirmationResponse(it) }
            if (parsed != null && !waiter.isCompleted) {
                AgentRuntime.log(LogLevel.INFO, "Voice confirmation: \"$heard\" -> ${if (parsed) "APPROVED" else "CANCELLED"}")
                waiter.complete(parsed)
            }
        }

        return try {
            val result = waiter.await()
            voiceJob.cancel()
            voice.stopSpeaking()
            scope.launch { voice.cancelListening() }
            AgentRuntime.log(LogLevel.INFO, "Confirmation result: ${if (result) "APPROVED" else "CANCELLED"}")
            result
        } finally {
            voiceJob.cancel()
            AgentRuntime.clearConfirmationWaiter()
        }
    }

    private suspend fun captureObservation(
        step: Int,
        forceScreenshot: Boolean,
        stuckCount: Int
    ): ScreenObservation {
        val treeObs = service.observeScreen(includeScreenshot = false)

        val wantsScreenshot = when (prefs.visionMode) {
            VisionMode.TREE_ONLY -> false
            VisionMode.ALWAYS -> true
            VisionMode.AUTO -> forceScreenshot || step == 1 || treeObs.clickableCount < 3 || stuckCount >= 3
        }

        return if (wantsScreenshot) {
            val withShot = service.observeScreen(includeScreenshot = true)
            withShot
        } else {
            treeObs
        }
    }

    private fun buildRequestContents(
        initialUserTurn: JSONObject,
        history: List<Exchange>
    ): JSONArray {
        val contents = JSONArray()
        // Keep the initial user turn (strip its screenshot once history has moved past it).
        val pinnedInitial = if (history.isEmpty()) initialUserTurn else stripInlineData(initialUserTurn)
        contents.put(pinnedInitial)

        val lastIndex = history.lastIndex
        history.forEachIndexed { idx, exchange ->
            contents.put(exchange.modelContent)
            val responseTurn = if (idx == lastIndex) {
                exchange.functionResponseTurn
            } else {
                stripInlineData(exchange.functionResponseTurn)
            }
            contents.put(responseTurn)
        }
        return contents
    }

    private fun trimHistory(history: MutableList<Exchange>, maxExchanges: Int = 10) {
        while (history.size > maxExchanges) {
            history.removeAt(0)
        }
    }

    private fun buildUserTurn(text: String, screenshotBase64: String?): JSONObject {
        val parts = JSONArray().put(JSONObject().put("text", text))
        if (!screenshotBase64.isNullOrBlank()) {
            parts.put(
                JSONObject().put(
                    "inline_data",
                    JSONObject()
                        .put("mime_type", "image/jpeg")
                        .put("data", screenshotBase64)
                )
            )
        }
        return JSONObject()
            .put("role", "user")
            .put("parts", parts)
    }

    private fun buildFunctionResponseTurn(
        functionName: String,
        resultText: String,
        nextObservationText: String,
        screenshotBase64: String?
    ): JSONObject {
        val parts = JSONArray()
            .put(
                JSONObject().put(
                    "functionResponse",
                    JSONObject()
                        .put("name", functionName)
                        .put("response", JSONObject().put("result", resultText))
                )
            )
            .put(JSONObject().put("text", nextObservationText))

        if (!screenshotBase64.isNullOrBlank()) {
            parts.put(
                JSONObject().put(
                    "inline_data",
                    JSONObject()
                        .put("mime_type", "image/jpeg")
                        .put("data", screenshotBase64)
                )
            )
        }
        return JSONObject()
            .put("role", "user")
            .put("parts", parts)
    }

    private fun stripInlineData(turn: JSONObject): JSONObject {
        val originalParts = turn.optJSONArray("parts") ?: return turn
        val filtered = JSONArray()
        for (i in 0 until originalParts.length()) {
            val part = originalParts.optJSONObject(i) ?: continue
            if (!part.has("inline_data")) {
                filtered.put(part)
            }
        }
        return JSONObject()
            .put("role", turn.optString("role", "user"))
            .put("parts", filtered)
    }

    private fun formatObservation(
        step: Int,
        maxSteps: Int,
        obs: ScreenObservation,
        stuckCount: Int
    ): String {
        val sb = StringBuilder()
        sb.appendLine("Step $step/$maxSteps")
        sb.appendLine("Foreground app: ${obs.packageName}")
        sb.appendLine("Screen: ${obs.screenWidth}x${obs.screenHeight}")
        if (stuckCount >= 2) {
            sb.appendLine("WARNING: Screen UI has not changed for $stuckCount consecutive steps. Try a different approach, request a screenshot, or ask the user for help.")
        }
        sb.appendLine("Screenshot attached: ${if (obs.screenshotBase64 != null) "yes" else "no"}")
        sb.appendLine("UI tree:")
        sb.append(obs.uiTreeText.ifBlank { "(empty)" })
        return sb.toString()
    }

    private fun buildSystemPrompt(goal: String): String = """
        You are GeminiWings, a voice-guided Android phone assistant operating the user's Pixel phone.
        USER GOAL: "$goal"

        Rules:
        1. Call exactly ONE tool per turn.
        2. Prefer open_app() to launch apps instead of swiping through the home screen.
        3. Prefer tap_node(node_id) whenever a matching element exists in the UI tree. Use tap_xy(x, y) only for elements visible in the screenshot but missing from the UI tree.
        4. When scrolling down to see more content, swipe from near the bottom of the screen toward the top.
        5. If the UI tree is sparse or unclear and no screenshot is attached, call request_screenshot().
        6. Call confirm_action(summary) BEFORE irreversible or sensitive actions (sending messages/emails, making payments, placing orders, deleting data, posting publicly).
        7. If you need clarification or hit a login/CAPTCHA/decision only the user knows, call ask_user(question).
        8. As soon as the goal is completed, call done(summary) with a brief, natural spoken summary.
        9. Never loop indefinitely. If stuck after a couple tries, try an alternative or ask the user.
    """.trimIndent()

    private fun shortActionLabel(name: String, args: JSONObject): String = when (name) {
        "tap_node" -> "Tap [${args.optInt("node_id")}]"
        "tap_xy" -> "Tap (${args.optInt("x")}, ${args.optInt("y")})"
        "long_press" -> "Long press"
        "swipe" -> "Swipe"
        "type_text" -> "Type \"${args.optString("text").take(16)}\""
        "press_key" -> "Key: ${args.optString("key")}"
        "open_app" -> "Open ${args.optString("name")}"
        "request_screenshot" -> "Capture screen"
        "wait" -> "Wait"
        "ask_user" -> "Ask user"
        "confirm_action" -> "Confirm"
        "done" -> "Done"
        else -> name
    }

    private suspend fun speakIfEnabled(text: String) {
        if (prefs.speakStatus) {
            voice.speakAndWait(text)
        }
    }

    private fun updateState(state: AgentState) {
        AgentRuntime.setState(state)
        onStateChanged(state)
    }
}
