package com.nimdroid.nvidia

import com.nimdroid.riva.asr.RecognitionConfig
import com.nimdroid.riva.asr.RecognizeRequest
import com.nimdroid.riva.asr.RivaSpeechRecognitionGrpc
import com.nimdroid.riva.audio.AudioEncoding
import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
import io.grpc.Metadata
import io.grpc.stub.MetadataUtils
import java.util.concurrent.TimeUnit

/**
 * Calls Whisper large-v3 on NVIDIA Cloud Functions with the Riva gRPC protocol.
 * The audio is raw 16 kHz mono PCM (LINEAR_PCM), not a WAV container.
 */
class RivaAsrClient(
    private val apiKey: String,
    functionId: String,
    hostSetting: String,
    language: String
) {
    private val channel: ManagedChannel
    private val stub: RivaSpeechRecognitionGrpc.RivaSpeechRecognitionBlockingStub
    val languageCode: String = when (language) {
        "ar" -> "ar"
        "en" -> "en"
        "fr" -> "fr"
        else -> "multi" // Whisper auto-detect
    }

    init {
        val host = hostSetting.substringBefore(':').ifBlank { "grpc.nvcf.nvidia.com" }
        val port = hostSetting.substringAfter(':', "443").toIntOrNull() ?: 443
        channel = ManagedChannelBuilder.forAddress(host, port)
            .useTransportSecurity()
            .maxInboundMessageSize(16 * 1024 * 1024)
            .build()

        val headers = Metadata().apply {
            put(Metadata.Key.of("function-id", Metadata.ASCII_STRING_MARSHALLER), functionId)
            put(
                Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER),
                "Bearer $apiKey"
            )
        }
        stub = RivaSpeechRecognitionGrpc.newBlockingStub(channel)
            .withDeadlineAfter(60, TimeUnit.SECONDS)
            .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers))
    }

    fun transcribe(pcm16: ByteArray): String {
        if (pcm16.isEmpty()) return ""
        val request = RecognizeRequest.newBuilder()
            .setConfig(
                RecognitionConfig.newBuilder()
                    .setEncoding(AudioEncoding.LINEAR_PCM)
                    .setSampleRateHertz(16_000)
                    .setLanguageCode(languageCode)
                    .setMaxAlternatives(1)
                    .setAudioChannelCount(1)
                    .setEnableAutomaticPunctuation(true)
                    .build()
            )
            .setAudio(com.google.protobuf.ByteString.copyFrom(pcm16))
            .build()
        val response = stub.recognize(request)
        return response.resultsList
            .flatMap { it.alternativesList }
            .map { it.transcript }
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .trim()
    }

    fun close() {
        channel.shutdown().awaitTermination(2, TimeUnit.SECONDS)
        if (!channel.isTerminated) channel.shutdownNow()
    }
}
