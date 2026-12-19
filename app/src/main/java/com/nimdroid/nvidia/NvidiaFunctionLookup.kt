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

    data class Result(
        val id: String?,
        val name: String?,
        val httpStatus: Int = 0,
        val bodyPreview: String = "",
        val totalCount: Int = 0,
        val matchedNames: List<String> = emptyList(),
        val matchedLines: List<String> = emptyList(),
        val candidates: List<Pair<String, String>> = emptyList(),
        val error: String? = null
    ) {
        val found: Boolean get() = !id.isNullOrBlank()
    }

    // Known offline-capable multilingual ASR function ids, used only when the account
    // has no list_functions scope (HTTP 401/403). The stale whisper id is excluded.
    val FALLBACK_IDS = listOf(
        "d3fe9151-442b-4204-a70d-5fcc597fd610" to "nvidia/parakeet-tdt-0.6b-v2"
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    // Status values that clearly mean "disabled". Anything else (including missing) is accepted.
    private val DISABLED_STATUSES = setOf(
        "disabled", "inactive", "deleted", "archived", "failed", "error", "deprecated"
    )

    // Broad keyword set so we do not miss functions whose names differ from our guess.
    private val KEYWORDS = listOf(
        "asr", "speech", "stt", "transcribe", "transcription", "riva", "audio",
        "whisper", "canary", "parakeet", "nemotron"
    )

    /**
     * Looks up an ASR function. Returns diagnostics even when nothing matches.
     * On HTTP 401/403 (no list_functions scope) falls back to known ids tested via gRPC.
     */
    fun lookup(apiKey: String, host: String = "grpc.nvcf.nvidia.com:443"): Result {
        if (apiKey.isBlank()) {
            return Result(null, null, error = "No NVIDIA API key")
        }
        // visibility must be repeated array params, not comma-joined.
        val url = "https://api.nvcf.nvidia.com/v2/nvcf/functions" +
            "?visibility=authorized&visibility=private&visibility=public"
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .get()
            .build()

        val response = try {
            client.newCall(request).execute()
        } catch (e: Exception) {
            return Result(null, null, error = "Network error: ${e.message}")
        }

        response.use { resp ->
            val status = resp.code
            val body = resp.body?.string().orEmpty()
            val preview = body.take(200)

            if (status == 401 || status == 403) {
                // No list_functions scope: try known ids via a tiny gRPC probe.
                val fallback = tryFallback(apiKey, host)
                if (fallback != null) {
                    return Result(
                        id = fallback.first,
                        name = fallback.second,
                        httpStatus = status,
                        bodyPreview = preview,
                        candidates = listOf(fallback.first to fallback.second),
                        error = "List endpoint returned HTTP $status; used fallback id"
                    )
                }
                return Result(
                    null, null,
                    httpStatus = status,
                    bodyPreview = preview,
                    error = "List endpoint returned HTTP $status (no list_functions scope). " +
                        "Enter the ASR function ID manually."
                )
            }

            if (!resp.isSuccessful) {
                return Result(
                    null, null,
                    httpStatus = status,
                    bodyPreview = preview,
                    error = "HTTP $status: ${resp.message}"
                )
            }

            val json = try { JSONObject(body) } catch (e: Exception) {
                return Result(null, null, httpStatus = status, bodyPreview = preview,
                    error = "Invalid JSON: ${e.message}")
            }
            val functions = json.optJSONArray("functions")
            val total = functions?.length() ?: 0

            val matchedNames = mutableListOf<String>()
            val matchedLines = mutableListOf<String>()
            val candidateList = mutableListOf<Triple<Int, String, String>>() // priority, id, name

            if (functions != null) {
                for (i in 0 until functions.length()) {
                    val obj = functions.optJSONObject(i) ?: continue
                    val st = obj.optString("status")
                    val name = obj.optString("name")
                    val id = obj.optString("id")
                    if (id.isBlank() || name.isBlank()) continue
                    val statusLower = st.lowercase()
                    if (statusLower in DISABLED_STATUSES) continue
                    val nameLower = name.lowercase()
                    if (!KEYWORDS.any { nameLower.contains(it) }) continue
                    matchedNames.add(name)
                    matchedLines.add("$id | ${st.ifBlank { "(no status)" }} | $name")
                    candidateList.add(Triple(priorityOf(name), id, name))
                }
            }

            if (candidateList.isEmpty()) {
                return Result(
                    null, null,
                    httpStatus = status,
                    bodyPreview = preview,
                    totalCount = total,
                    matchedNames = matchedNames,
                    matchedLines = matchedLines,
                    candidates = emptyList(),
                    error = "No ASR function found ($total functions returned)."
                )
            }

            candidateList.sortBy { it.first }
            val best = candidateList.first()
            val candidates = candidateList.map { it.second to it.third }
            return Result(
                id = best.second,
                name = best.third,
                httpStatus = status,
                bodyPreview = preview,
                totalCount = total,
                matchedNames = matchedNames,
                matchedLines = matchedLines,
                candidates = candidates
            )
        }
    }

    private fun tryFallback(apiKey: String, host: String): Pair<String, String>? {
        for ((id, name) in FALLBACK_IDS) {
            if (probeId(apiKey, id, host)) return id to name
        }
        return null
    }

    private fun probeId(apiKey: String, id: String, host: String): Boolean {
        return try {
            val asr = RivaAsrClient(apiKey, id, host, "auto")
            // 0.5s of silence; success (even empty transcript) means the id is valid.
            val pcm = ByteArray(16000)
            asr.transcribe(pcm)
            asr.close()
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun priorityOf(name: String): Int {
        val lower = name.lowercase()
        return when {
            lower.contains("whisper") -> 0
            lower.contains("multilingual") && (lower.contains("ar") || lower.contains("arabic")) -> 1
            lower.contains("multilingual") -> 2
            lower.contains("canary") -> 3
            lower.contains("parakeet") -> 4
            lower.contains("nemotron") -> 5
            else -> 6
        }
    }
}
