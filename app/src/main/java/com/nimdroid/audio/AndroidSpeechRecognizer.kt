package com.nimdroid.audio

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

class AndroidSpeechRecognizerHelper(private val context: Context) {

    fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

    suspend fun listenOnce(languageCode: String): String {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            throw IllegalStateException("Android speech recognizer is not available on this phone")
        }
        return withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, toAndroidLanguage(languageCode))
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }
                var resumed = false
                val listener = object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onError(error: Int) {
                        if (!resumed) {
                            resumed = true
                            cont.resume("")
                        }
                        runCatching { recognizer.destroy() }
                    }
                    override fun onResults(results: Bundle?) {
                        if (resumed) return
                        resumed = true
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        cont.resume(matches?.firstOrNull()?.trim().orEmpty())
                        runCatching { recognizer.destroy() }
                    }
                    override fun onPartialResults(partialResults: Bundle?) {}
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
