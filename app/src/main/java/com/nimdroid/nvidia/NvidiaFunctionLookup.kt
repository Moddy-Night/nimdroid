package com.nimdroid.nvidia

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Resolves an ASR function id at runtime instead of hard-coding it.
 * NVIDIA rotates function ids per release, so a stale id returns NOT_FOUND.
 */
object NvidiaFunctionLookup {

    data class Result(val id: String, val name: String)

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /**
     * Looks up an ACTIVE ASR function matching whisper / nemotron-asr / canary / parakeet.
     * Returns null when none is found. Throws IOException on network/HTTP errors.
     */
    fun lookup(apiKey: String): Result? {
        if (apiKey.isBlank()) throw IOException("No NVIDIA API key")
        val url = "https://api.nvcf.nvidia.com/v2/nvcf/functions?visibility=public,authorized"
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code}: ${response.message}")
            }
            val body = response.body?.string() ?: return null
            val json = JSONObject(body)
            val functions = json.optJSONArray("functions") ?: return null

            val matches = mutableListOf<Pair<Int, Result>>()
            for (i in 0 until functions.length()) {
                val obj = functions.optJSONObject(i) ?: continue
                val status = obj.optString("status")
                val name = obj.optString("name")
                val id = obj.optString("id")
                if (status != "ACTIVE") continue
                if (id.isBlank() || name.isBlank()) continue
                if (!name.matches(Regex("whisper|nemotron-asr|canary|parakeet", RegexOption.IGNORE_CASE))) continue
                matches.add(priorityOf(name) to Result(id, name))
            }
            if (matches.isEmpty()) return null
            matches.sortBy { it.first }
            return matches.first().second
        }
    }

    private fun priorityOf(name: String): Int {
        val lower = name.lowercase()
        return when {
            lower.contains("whisper") -> 0
            lower.contains("nemotron") && lower.contains("asr") -> 1
            lower.contains("canary") -> 2
            lower.contains("parakeet") -> 3
            else -> 4
        }
    }
}
