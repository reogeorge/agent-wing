package com.geminiwings.app.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class GeminiFunctionCall(
    val name: String,
    val args: JSONObject
)

data class GeminiReply(
    val rawModelContent: JSONObject,
    val functionCall: GeminiFunctionCall?,
    val text: String?
)

class GeminiClient {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun generateNextAction(
        apiKey: String,
        model: String,
        systemPrompt: String,
        contents: JSONArray
    ): Result<GeminiReply> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("Gemini API key is missing. Set it in the GeminiWings app.")
            )
        }

        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"

        val body = JSONObject().apply {
            put(
                "system_instruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
            )
            put("contents", contents)
            put("tools", JSONArray().put(JSONObject().put("function_declarations", buildToolDeclarations())))
            put(
                "tool_config",
                JSONObject().put(
                    "function_calling_config",
                    JSONObject().put("mode", "AUTO")
                )
            )
            put("generation_config", JSONObject().put("temperature", 0.2))
        }

        val request = Request.Builder()
            .url(url)
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        try {
            httpClient.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val apiMessage = runCatching {
                        JSONObject(rawBody).optJSONObject("error")?.optString("message").orEmpty()
                    }.getOrDefault("")
                    val detail = apiMessage.ifBlank { rawBody.take(300) }
                    return@withContext Result.failure(
                        IOException("Gemini API error ${response.code}: $detail")
                    )
                }

                val json = JSONObject(rawBody)
                val candidates = json.optJSONArray("candidates")
                val firstCandidate = candidates?.optJSONObject(0)
                    ?: return@withContext Result.failure(
                        IOException("Gemini returned no candidates")
                    )

                val content = firstCandidate.optJSONObject("content")
                    ?: return@withContext Result.failure(
                        IOException("Gemini returned empty content")
                    )

                val parts = content.optJSONArray("parts") ?: JSONArray()
                var fnCall: GeminiFunctionCall? = null
                val textParts = mutableListOf<String>()

                for (i in 0 until parts.length()) {
                    val part = parts.optJSONObject(i) ?: continue
                    val fc = part.optJSONObject("functionCall")
                    if (fc != null && fnCall == null) {
                        fnCall = GeminiFunctionCall(
                            name = fc.optString("name", ""),
                            args = fc.optJSONObject("args") ?: JSONObject()
                        )
                    }
                    val t = part.optString("text", "")
                    if (t.isNotBlank()) {
                        textParts.add(t)
                    }
                }

                Result.success(
                    GeminiReply(
                        rawModelContent = content,
                        functionCall = fnCall,
                        text = textParts.joinToString("\n").ifBlank { null }
                    )
                )
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun buildToolDeclarations(): JSONArray = JSONArray().apply {
        put(
            fnDecl(
                name = "tap_node",
                description = "Tap the center of an interactive UI element by its numbered node_id from the UI tree. Prefer this over tap_xy whenever a node_id is available.",
                properties = JSONObject().put("node_id", prop("INTEGER", "Numbered node ID from the UI tree")),
                required = listOf("node_id")
            )
        )
        put(
            fnDecl(
                name = "tap_xy",
                description = "Tap raw screen pixel coordinates. Use only when the target is not in the UI tree (e.g., visible only in the screenshot, canvas, or map).",
                properties = JSONObject()
                    .put("x", prop("INTEGER", "X coordinate in screen pixels"))
                    .put("y", prop("INTEGER", "Y coordinate in screen pixels")),
                required = listOf("x", "y")
            )
        )
        put(
            fnDecl(
                name = "long_press",
                description = "Long-press at raw screen pixel coordinates.",
                properties = JSONObject()
                    .put("x", prop("INTEGER", "X coordinate in screen pixels"))
                    .put("y", prop("INTEGER", "Y coordinate in screen pixels")),
                required = listOf("x", "y")
            )
        )
        put(
            fnDecl(
                name = "swipe",
                description = "Perform a swipe gesture from (x1, y1) to (x2, y2). To scroll down (reveal content below), swipe from bottom toward top.",
                properties = JSONObject()
                    .put("x1", prop("INTEGER", "Start X pixel coordinate"))
                    .put("y1", prop("INTEGER", "Start Y pixel coordinate"))
                    .put("x2", prop("INTEGER", "End X pixel coordinate"))
                    .put("y2", prop("INTEGER", "End Y pixel coordinate"))
                    .put("duration_ms", prop("INTEGER", "Swipe duration in ms (default 350, range 100-1500)")),
                required = listOf("x1", "y1", "x2", "y2")
            )
        )
        put(
            fnDecl(
                name = "type_text",
                description = "Type text into an input field. If node_id is provided, taps that field first to focus it.",
                properties = JSONObject()
                    .put("text", prop("STRING", "Text to type"))
                    .put("node_id", prop("INTEGER", "Optional node_id of the text field to focus first"))
                    .put("press_enter", prop("BOOLEAN", "Whether to press Enter/Search after typing")),
                required = listOf("text")
            )
        )
        put(
            fnDecl(
                name = "press_key",
                description = "Press a system navigation key.",
                properties = JSONObject().put(
                    "key",
                    JSONObject()
                        .put("type", "STRING")
                        .put("description", "Key to press")
                        .put("enum", JSONArray(listOf("back", "home", "recents", "enter")))
                ),
                required = listOf("key")
            )
        )
        put(
            fnDecl(
                name = "open_app",
                description = "Launch an installed app directly by name or package name. Much faster than swiping the home screen.",
                properties = JSONObject().put("name", prop("STRING", "App name or package name")),
                required = listOf("name")
            )
        )
        put(
            fnDecl(
                name = "request_screenshot",
                description = "Request a fresh screenshot in the next observation when the UI tree is ambiguous or incomplete.",
                properties = JSONObject(),
                required = emptyList()
            )
        )
        put(
            fnDecl(
                name = "wait",
                description = "Wait briefly for loading animations, web pages, or transitions.",
                properties = JSONObject().put("seconds", prop("NUMBER", "Seconds to wait (0.5 to 5)")),
                required = listOf("seconds")
            )
        )
        put(
            fnDecl(
                name = "ask_user",
                description = "Speak a brief question to the user and listen for their spoken reply.",
                properties = JSONObject().put("question", prop("STRING", "Concise question to ask the user")),
                required = listOf("question")
            )
        )
        put(
            fnDecl(
                name = "confirm_action",
                description = "Ask the user for explicit confirmation before irreversible or sensitive actions (sending messages/emails, payments, purchases, deleting data, posting publicly).",
                properties = JSONObject().put("summary", prop("STRING", "Clear summary of the action awaiting confirmation")),
                required = listOf("summary")
            )
        )
        put(
            fnDecl(
                name = "done",
                description = "Finish the task and speak a concise final summary to the user.",
                properties = JSONObject().put("summary", prop("STRING", "Short spoken summary of what was accomplished")),
                required = listOf("summary")
            )
        )
    }

    private fun fnDecl(
        name: String,
        description: String,
        properties: JSONObject,
        required: List<String>
    ): JSONObject = JSONObject().apply {
        put("name", name)
        put("description", description)
        put(
            "parameters",
            JSONObject()
                .put("type", "OBJECT")
                .put("properties", properties)
                .apply {
                    if (required.isNotEmpty()) {
                        put("required", JSONArray(required))
                    }
                }
        )
    }

    private fun prop(type: String, description: String): JSONObject = JSONObject().apply {
        put("type", type)
        put("description", description)
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
