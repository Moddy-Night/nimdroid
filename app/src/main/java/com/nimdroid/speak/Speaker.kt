package com.nimdroid.speak

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.nimdroid.agent.AgentBus
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Speaks the model reply with the phone TextToSpeech engine. */
class Speaker(context: Context) {

    private val ready = CountDownLatch(1)
    private var langTag = "ar"
    private val tts = TextToSpeech(context.applicationContext) { status ->
        if (status == TextToSpeech.SUCCESS) ready.countDown()
    }

    @Volatile
    private var spoken = CountDownLatch(0)

    init {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                spoken.countDown()
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                spoken.countDown()
            }
        })
    }

    fun setLanguage(tag: String) {
        langTag = tag
        if (!ready.await(2, TimeUnit.SECONDS)) return
        applyLanguage()
    }

    private fun applyLanguage() {
        val locale = when (langTag) {
            "ar" -> Locale.forLanguageTag("ar")
            "fr" -> Locale.forLanguageTag("fr-FR")
            "en" -> Locale.US
            else -> Locale.getDefault()
        }
        val result = tts.setLanguage(locale)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            tts.setLanguage(Locale.US)
            AgentBus.addLog("TTS voice not installed for $locale. Using English.")
        }
    }

    /** Speaks and waits until done, with a cap so the loop never hangs. */
    fun speak(text: String, timeoutMs: Long = 20_000) {
        if (text.isBlank()) return
        if (!ready.await(2, TimeUnit.SECONDS)) return
        applyLanguage()
        spoken = CountDownLatch(1)
        val id = "nimdroid-${System.currentTimeMillis()}"
        tts.speak(text.take(600), TextToSpeech.QUEUE_FLUSH, null, id)
        spoken.await(timeoutMs, TimeUnit.MILLISECONDS)
    }

    fun stop() {
        try {
            tts.stop()
        } catch (_: Exception) {
        }
        spoken.countDown()
    }

    fun shutdown() {
        try {
            tts.stop()
            tts.shutdown()
        } catch (_: Exception) {
        }
    }
}
