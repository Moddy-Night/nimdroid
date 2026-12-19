package com.nimdroid.nvidia

import android.util.Base64
import com.nimdroid.agent.AgentAction
import com.nimdroid.agent.AgentBus
import com.nimdroid.debug.ErrorReporter
import com.nimdroid.capture.ScreenCapture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** Sends the transcript and one screenshot to a vision model on NVIDIA NIM and gets one action. */
class NimChatClient(
    private val apiKey: String,
    private val model: String
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
        .build()

    private val json = Json { isLenient = true; ignoreUnknownKeys = true }

    suspend fun decide(
        transcript: String,
        frame: ScreenCapture.Frame,
        uiTree: String,
        appPackage: String,
        language: String,
        history: List<String>
    ): AgentAction? = withContext(Dispatchers.IO) {
        val base64 = Base64.encodeToString(frame.jpeg, Base64.NO_WRAP)
        val userText = buildString {
            append("User said: ").append(transcript).append('\n')
            append("Current app: ").append(appPackage.ifBlank { "unknown" }).append('\n')
            append("Screenshot: ").append(frame.width).append('x').append(frame.height)
            append(". Coordinates in this request are 0..1000 on both axes.\n")
            if (history.isNotEmpty()) {
                append("Recent turns:\n")
                history.takeLast(3).forEach { append("- ").append(it.take(160)).append('\n') }
            }
            if (uiTree.isNotBlank()) {
                append("Visible UI elements (normalized):\n").append(uiTree.take(1600))
            }
        }

        val payload = buildJsonObject {
            put("model", model)
            put("temperature", 0.1)
            put("top_p", 0.9)
            put("max_tokens", 300)
            putJsonArray("messages") {
                addJsonObject {
                    put("role", "system")
                    put("content", systemPrompt(language))
                }
                addJsonObject {
                    put("role", "user")
                    putJsonArray("content") {
                        addJsonObject {
                            put("type", "text")
                            put("text", userText)
                        }
                        addJsonObject {
                            put("type", "image_url")
                            putJsonObject("image_url") {
                                put("url", "data:image/jpeg;base64,$base64")
                            }
                        }
                    }
                }
            }
        }

        val request = Request.Builder()
            .url(ENDPOINT)
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .post(payload.toString().toRequestBody(JSON))
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    AgentBus.addLog("NIM HTTP ${response.code}: ${body.take(120)}")
                    ErrorReporter.record("NVIDIA API", "HTTP ${response.code}: ${body.take(200)}")
                    return@withContext null
                }
                val content = extractContent(body) ?: run {
                    AgentBus.addLog("NIM reply had no content")
                    return@withContext null
                }
                val obj = extractJsonObject(content) ?: run {
                    AgentBus.addLog("NIM reply was not JSON: ${content.take(80)}")
                    return@withContext null
                }
                AgentAction.fromJson(obj) ?: run {
                    AgentBus.addLog("NIM action rejected: ${content.take(80)}")
                    null
                }
            }
        } catch (e: Exception) {
            AgentBus.addLog("NIM error: ${e.message?.take(80)}")
            ErrorReporter.record("NVIDIA API", e.message ?: "request failed", e)
            null
        }
    }

    private fun extractContent(body: String): String? = try {
        val root = json.parseToJsonElement(body).jsonObject
        val choices = root["choices"] as? JsonArray ?: return null
        choices.firstOrNull()?.jsonObject
            ?.get("message")?.jsonObject
            ?.get("content")?.jsonPrimitive?.content
    } catch (_: Exception) {
        null
    }

    private fun extractJsonObject(text: String): JsonObject? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return try {
            json.parseToJsonElement(text.substring(start, end + 1)) as? JsonObject
        } catch (_: Exception) {
            null
        }
    }

    private fun systemPrompt(language: String): String {
        val replyLanguage = when (language) {
            "ar" -> "Arabic"
            "fr" -> "French"
            "en" -> "English"
            else -> "the language the user spoke"
        }
        return """
            You are the eyes and hands of a blind Android user. You see one screenshot and one spoken request.
            Return exactly one JSON object. No markdown, no extra text.

            Actions:
            {"action":"tap","x":0-1000,"y":0-1000,"say":"..."}
            {"action":"swipe","x":0,"y":0,"x2":0,"y2":0,"durationMs":300,"say":"..."}
            {"action":"scroll","direction":"up|down|left|right","amount":1,"say":"..."}
            {"action":"type","text":"...","say":"..."}
            {"action":"key","name":"back|home|recents","say":"..."}
            {"action":"wait","ms":800,"say":"..."}
            {"action":"done","say":"..."}

            Rules:
            - x,y are normalized: 0,0 is the top-left corner, 1000,1000 is the bottom-right.
            - Tap the center of the target control. Use the UI element list when it matches the request.
            - Do one small step at a time. Do not try to finish a long task in one action.
            - If the app is still loading or you are not sure, use "wait".
            - Never tap ads, permission dialogs, or payment screens unless the user asked for that exact step.
            - "say" is a short spoken answer in $replyLanguage, at most 20 words. Use it to tell the user what you did or what you need.
            - Use "done" only when the request is complete or you must ask the user something.
        """.trimIndent()
    }

    companion object {
        private const val ENDPOINT = "https://integrate.api.nvidia.com/v1/chat/completions"
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
