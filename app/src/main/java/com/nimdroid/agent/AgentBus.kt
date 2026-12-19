package com.nimdroid.agent

import kotlinx.coroutines.flow.MutableStateFlow

enum class AgentState {
    IDLE,
    LISTENING,
    TRANSCRIBING,
    THINKING,
    ACTING,
    SPEAKING,
    ERROR
}

/** Small process-wide bus so the activity, the service and the overlay can show the same state. */
object AgentBus {
    val state = MutableStateFlow(AgentState.IDLE)
    val sessionActive = MutableStateFlow(false)
    val transcript = MutableStateFlow("")
    val partialTranscript = MutableStateFlow("")
    val lastAction = MutableStateFlow("")
    val log = MutableStateFlow<List<String>>(emptyList())

    /** Set by the running service. The overlay Stop button calls it. */
    @Volatile
    var stopRequest: (() -> Unit)? = null

    fun addLog(line: String) {
        val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        log.value = (log.value + "$stamp  $line").takeLast(50)
    }

    fun reset() {
        state.value = AgentState.IDLE
        transcript.value = ""
        partialTranscript.value = ""
        lastAction.value = ""
        log.value = emptyList()
    }
}
