package com.nimdroid.audio

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.nimdroid.agent.AgentBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Wraps Android's built-in speech recognizer (Google speech service) so it can
 * be used as a fallback when NVIDIA ASR keeps failing. It captures audio from
 * the microphone itself, so AudioCapture must be stopped before using it.
 */
class AndroidSpeechRecognizerHelper(private val context: Context) {

    fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

    suspend fun listenOnce(
        languageCode: String,
        onPartial: (String) -> Unit = {},
        earlyFinal: (String) -> Boolean = { false }
    ): String {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            throw IllegalStateException("Android speech recognizer is not available on this phone")
        }
        return withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, toAndroidLanguage(languageCode))
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }
                var resumed = false
                fun finish(value: String) {
                    if (resumed) return
                    resumed = true
                    cont.resume(value)
                    runCatching { recognizer.destroy() }
                }
                val listener = object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onError(error: Int) {
                        finish("")
                    }
                    override fun onResults(results: Bundle?) {
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        finish(matches?.firstOrNull()?.trim().orEmpty())
                    }
                    override fun onPartialResults(partialResults: Bundle?) {
                        val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val partial = matches?.firstOrNull()?.trim().orEmpty()
                        if (partial.isBlank()) return
                        AgentBus.partialTranscript.value = partial
                        onPartial(partial)
                        if (earlyFinal(partial)) {
                            finish(partial)
                        }
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                }
                recognizer.setRecognitionListener(listener)
                recognizer.startListening(intent)
                cont.invokeOnCancellation {
                    runCatching { recognizer.destroy() }
                }
            }
        }
    }

    private fun toAndroidLanguage(code: String): String = when (code.lowercase()) {
        "ar" -> "ar-SA"
        "en" -> "en-US"
        "fr" -> "fr-FR"
        else -> java.util.Locale.getDefault().toLanguageTag().ifBlank { "ar-SA" }
    }
}
