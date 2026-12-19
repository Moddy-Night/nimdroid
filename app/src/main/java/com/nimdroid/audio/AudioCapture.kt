package com.nimdroid.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.nimdroid.agent.AgentBus
import kotlinx.coroutines.channels.Channel
import java.io.ByteArrayOutputStream
import kotlin.math.sqrt

/**
 * Records 16 kHz mono audio and cuts it into utterances with a simple energy gate.
 * This is not a full voice detector. It works best in a quiet room.
 */
class AudioCapture {

    private val utterances = Channel<ByteArray>(Channel.CONFLATED)
    private var record: AudioRecord? = null
    private var thread: Thread? = null

    @Volatile
    private var running = false

    fun start(): Boolean {
        if (running) return true
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) return false
        val bufferSize = maxOf(minBuffer * 2, SAMPLE_RATE / 2)
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
        } catch (e: Exception) {
            AgentBus.addLog("Mic error: ${e.message}")
            return false
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return false
        }
        record = recorder
        running = true
        recorder.startRecording()
        thread = Thread({ loop(recorder) }, "nimdroid-audio").apply { start() }
        return true
    }

    @SuppressLint("MissingPermission")
    private fun loop(recorder: AudioRecord) {
        val frame = ShortArray(FRAME_SAMPLES)
        val utterance = ByteArrayOutputStream()
        var speechMs = 0
        var silenceMs = 0
        var active = false
        var totalMs = 0

        while (running) {
            val read = recorder.read(frame, 0, frame.size)
            if (read <= 0) continue
            var sum = 0.0
            for (i in 0 until read) {
                val v = frame[i].toDouble()
                sum += v * v
            }
            val rms = sqrt(sum / read)
            val speech = rms > RMS_THRESHOLD

            if (!active) {
                if (speech) {
                    speechMs += FRAME_MS
                    if (speechMs >= START_MS) {
                        active = true
                        totalMs = speechMs
                        silenceMs = 0
                        utterance.reset()
                        utterance.write(Wav.shortsToBytes(frame, read))
                    }
                } else {
                    speechMs = 0
                }
            } else {
                utterance.write(Wav.shortsToBytes(frame, read))
                totalMs += FRAME_MS
                if (speech) silenceMs = 0 else silenceMs += FRAME_MS
                if (silenceMs >= END_SILENCE_MS || totalMs >= MAX_UTTERANCE_MS) {
                    if (totalMs >= MIN_UTTERANCE_MS) {
                        utterances.trySend(utterance.toByteArray())
                    }
                    active = false
                    speechMs = 0
                    silenceMs = 0
                    totalMs = 0
                    utterance.reset()
                }
            }
        }
    }

    suspend fun nextUtterance(): ByteArray = utterances.receive()

    fun stop() {
        running = false
        try {
            record?.stop()
        } catch (_: Exception) {
        }
        thread?.join(400)
        record?.release()
        record = null
        thread = null
        utterances.close()
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val FRAME_MS = 20
        private const val FRAME_SAMPLES = SAMPLE_RATE / 1000 * FRAME_MS
        private const val START_MS = 60
        private const val END_SILENCE_MS = 700
        private const val MIN_UTTERANCE_MS = 300
        private const val MAX_UTTERANCE_MS = 8_000
        private const val RMS_THRESHOLD = 650.0
    }
}
