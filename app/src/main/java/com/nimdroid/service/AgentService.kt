package com.nimdroid.service

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.provider.MediaStore
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.media.AudioManager
import android.speech.SpeechRecognizer
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.nimdroid.MainActivity
import com.nimdroid.access.NimAccessibilityService
import com.nimdroid.agent.AgentAction
import com.nimdroid.agent.AgentBus
import com.nimdroid.agent.AgentState
import com.nimdroid.audio.AudioCapture
import com.nimdroid.audio.FastCommandParser
import com.nimdroid.capture.ScreenCapture
import com.nimdroid.data.SettingsStore
import com.nimdroid.debug.ErrorReporter
import com.nimdroid.nvidia.NimChatClient
import com.nimdroid.nvidia.RivaAsrClient
import com.nimdroid.speak.Speaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.async

class AgentService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var sessionJob: Job? = null
    private var overlayJob: Job? = null

    private var projection: MediaProjection? = null
    private var capture: ScreenCapture? = null
    private var audio: AudioCapture? = null
    private var speaker: Speaker? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var stopping = false

    private var previousUncaught: Thread.UncaughtExceptionHandler? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stopSession("Screen sharing ended")
        }
    }

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) stopSession("Screen off")
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        previousUncaught = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            ErrorReporter.record("Uncaught exception", e.message ?: "crash", e)
            previousUncaught?.uncaughtException(t, e)
        }
        createChannel()
        registerReceiver(
            screenOffReceiver,
            IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSession("Stopped by user")
                return START_NOT_STICKY
            }

            ACTION_START -> {
                if (stopping) return START_NOT_STICKY
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val data = intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                if (data == null) {
                    showToast("No screen capture permission result")
                    stopSession("No screen capture permission")
                    return START_NOT_STICKY
                }
                startForegroundNow("Starting session")
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    if (!stopping) begin(resultCode, data)
                }, 1000)
                return START_NOT_STICKY
            }
        }
        return START_NOT_STICKY
    }

    private fun begin(resultCode: Int, data: Intent, attempt: Int = 0) {
        if (stopping) return
        if (attempt == 0) {
            AgentBus.reset()
            if (SettingsStore(this).apiKey.isBlank()) {
                stopSession("No NVIDIA API key")
                return
            }
            if (!NimAccessibilityService.isConnected()) {
                stopSession("Accessibility service is off")
                return
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                stopSession("Microphone permission is missing")
                return
            }
        }

        val bounds = getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        val projectionManager = getSystemService(MediaProjectionManager::class.java)
        val p = try {
            projectionManager.getMediaProjection(resultCode, data)
        } catch (e: Exception) {
            AgentBus.addLog("Projection error (attempt $attempt): ${e.message?.take(120)}")
            ErrorReporter.record("Screen capture", e.message ?: "getMediaProjection failed", e)
            showToast("Screen capture failed: ${e.message?.take(80) ?: "unknown error"}")
            null
        }
        if (p == null) {
            if (attempt < 2) {
                AgentBus.addLog("Retrying screen capture in 1000 ms")
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    if (!stopping) begin(resultCode, data, attempt + 1)
                }, 1000)
                return
            }
            showToast("Screen capture was not allowed. Tap START to try again.")
            AgentBus.addLog("Screen capture was refused")
            stopSession("Screen capture was refused")
            return
        }
        projection = p
        projection?.registerCallback(projectionCallback, android.os.Handler(mainLooper))

        capture = ScreenCapture(this, projection!!, bounds.width(), bounds.height()).also { it.start() }

        val androidAvailable = SpeechRecognizer.isRecognitionAvailable(this)
        if (androidAvailable) {
            // Android SpeechRecognizer captures the mic itself; do not run AudioCapture.
            audio = null
            AgentBus.addLog("Android SpeechRecognizer available; using it as fast path")
        } else {
            audio = AudioCapture().also {
                if (!it.start()) {
                    stopSession("Could not start the microphone")
                    return
                }
            }
        }

        speaker = Speaker(this).also { it.setLanguage(SettingsStore(this).language) }

        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nimdroid:session")
            .apply { acquire(SESSION_CAP_MS + 60_000) }

        AgentBus.sessionActive.value = true
        AgentBus.stopRequest = { stopSession("Stopped from the overlay") }
        NimAccessibilityService.instance?.showOverlay()
        NimAccessibilityService.instance?.updateOverlay("Listening")

        overlayJob = scope.launch {
            kotlinx.coroutines.flow.combine(AgentBus.state, AgentBus.partialTranscript) { state, partial ->
                state to partial
            }.collect { (state, partial) ->
                val text = if (partial.isNotBlank()) "$partial ..." else labelFor(state)
                NimAccessibilityService.instance?.updateOverlay(text)
                NimAccessibilityService.instance?.updateCharacter(state)
            }
        }

        sessionJob = scope.launch {
            launch {
                delay(SESSION_CAP_MS)
                stopSession("Session time limit reached (10 min)")
            }
            runAgent()
        }
        AgentBus.addLog("Session started")
    }

    private suspend fun runAgent() {
        val store = SettingsStore(this)
        val androidAsr = com.nimdroid.audio.AndroidSpeechRecognizerHelper(this)
        val androidAvailable = androidAsr.isAvailable()

        // Resolve the ASR function id at runtime; NVIDIA rotates these ids per release.
        var asrFunctionId = store.asrFunctionId
        var asrFunctionName = store.asrFunctionName
        var lookupCandidates: List<Pair<String, String>> = emptyList()
        val didLookup = asrFunctionId.isBlank() || asrFunctionId == SettingsStore.STALE_ASR_FUNCTION
        if (didLookup) {
            val res = try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    com.nimdroid.nvidia.NvidiaFunctionLookup.lookup(store.apiKey, store.asrHost)
                }
            } catch (e: Exception) {
                AgentBus.addLog("ASR lookup failed: ${e.message?.take(80)}")
                ErrorReporter.record("ASR", "Function lookup failed: ${e.message ?: "unknown"}", e)
                showToast("ASR function lookup failed: ${e.message?.take(60) ?: "unknown"}")
                null
            }
            if (res == null || !res.found) {
                val msg = res?.error ?: "No ASR function found."
                AgentBus.addLog("ASR lookup: $msg (HTTP ${res?.httpStatus ?: 0}, ${res?.totalCount ?: 0} functions)")
                if (res?.matchedNames?.isNotEmpty() == true) {
                    AgentBus.addLog("Matched names: ${res.matchedNames.joinToString()}")
                }
                res?.matchedLines?.forEach { line ->
                    AgentBus.addLog("ASR func: $line")
                }
                if (res?.bodyPreview?.isNotBlank() == true) {
                    AgentBus.addLog("Response: ${res.bodyPreview.take(120)}")
                }
                lookupCandidates = res?.candidates.orEmpty()
                    .filterNot { store.isAsrFunctionDead(it.first) }
            } else {
                asrFunctionId = res.id!!
                asrFunctionName = res.name.orEmpty()
                lookupCandidates = res.candidates
                    .filterNot { store.isAsrFunctionDead(it.first) }
                store.asrFunctionId = res.id
                store.asrFunctionName = res.name.orEmpty()
                AgentBus.addLog("ASR function: ${res.name} (${res.id})")
            }
        }

        val candidateQueue = ArrayDeque<Pair<String, String>>()
        if (lookupCandidates.isNotEmpty()) {
            for (c in lookupCandidates) {
                val (cid, cname) = c
                if (cname.contains("streaming", true)) {
                    AgentBus.addLog("Skipping streaming-only model: $cname | $cid")
                    continue
                }
                if (store.isAsrFunctionDead(cid)) continue
                if (candidateQueue.none { it.first == cid }) candidateQueue.add(cid to cname)
            }
        } else if (asrFunctionId.isNotBlank() &&
            asrFunctionId != SettingsStore.STALE_ASR_FUNCTION &&
            !store.isAsrFunctionDead(asrFunctionId)
        ) {
            candidateQueue.add(asrFunctionId to (asrFunctionName.ifBlank { asrFunctionId }))
        }
        if (candidateQueue.isEmpty()) {
            AgentBus.addLog("No NVIDIA candidates; using Android SpeechRecognizer")
        }

        // Android is the immediate fast path when available.
        var useAndroid = androidAvailable
        if (androidAvailable) {
            AgentBus.addLog("NVIDIA ASR down, using Android only")
            audio?.stop()
            audio = null
        }

        var currentAsr: com.nimdroid.nvidia.RivaAsrClient? = null
        fun openAsr(id: String, name: String) {
            currentAsr?.close()
            currentAsr = com.nimdroid.nvidia.RivaAsrClient(store.apiKey, id, store.asrHost, store.language)
            asrFunctionId = id
            asrFunctionName = name
            store.asrFunctionId = id
            store.asrFunctionName = name
            AgentBus.addLog("ASR using: $name | $id | language=${store.language} -> language_code=${currentAsr?.languageCode}")
        }

        if (!useAndroid && candidateQueue.isNotEmpty()) {
            val first = candidateQueue.removeFirst()
            openAsr(first.first, first.second)
        }

        val chat = NimChatClient(store.apiKey, store.visionModel)
        val history = mutableListOf<String>()
        var actions = 0
        var consecutiveErrors = 0

        var nvidiaFailuresInARow = 0

        try {
            runAgent_loop@ while (currentCoroutineContext().isActive) {
                if (useAndroid) {
                    AgentBus.state.value = AgentState.LISTENING
                    AgentBus.partialTranscript.value = ""
                    val transcript = try {
                        androidAsr.listenOnce(
                            store.language,
                            onPartial = { partial ->
                                AgentBus.partialTranscript.value = partial
                                AgentBus.addLog("Android live: $partial")
                            },
                            earlyFinal = { partial ->
                                FastCommandParser.parse(partial, this@AgentService) is FastCommandParser.Command.OpenApp
                            }
                        )
                    } catch (e: Exception) {
                        AgentBus.addLog("Android ASR error: ${e.message?.take(80)}")
                        ErrorReporter.record("ASR", e.message ?: "Android ASR failed", e)
                        ""
                    }
                    AgentBus.addLog("Android final: ${transcript.take(120)}")
                    AgentBus.partialTranscript.value = ""

                    if (transcript.isBlank()) {
                        delay(300)
                        continue@runAgent_loop
                    }
                    consecutiveErrors = 0
                    AgentBus.transcript.value = transcript
                    AgentBus.addLog("Heard: ${transcript.take(80)}")

                    val fastCmd = FastCommandParser.parse(transcript, this@AgentService)
                    if (fastCmd != null) {
                        AgentBus.addLog("Fast command: ${fastCommandName(fastCmd)}")
                        executeFastCommand(fastCmd)
                        speaker?.speak("تم")
                        AgentBus.partialTranscript.value = ""
                        delay(200)
                        continue@runAgent_loop
                    }

                    if (needsConfirmation(transcript)) {
                        speaker?.speak("This step can change or delete something. Say yes to continue.")
                        val confirmText = try {
                            androidAsr.listenOnce(store.language)
                        } catch (_: Exception) {
                            ""
                        }
                        if (!isYes(confirmText)) {
                            speaker?.speak("Cancelled.")
                            AgentBus.addLog("Action cancelled by user")
                            continue@runAgent_loop
                        }
                    }

                    val frame = capture?.awaitFrame(1200)
                    if (frame == null) {
                        AgentBus.addLog("No screen frame")
                        delay(400)
                        continue@runAgent_loop
                    }

                    AgentBus.state.value = AgentState.THINKING
                    val action = chat.decide(
                        transcript = transcript,
                        frame = frame,
                        uiTree = NimAccessibilityService.instance?.screenSummary().orEmpty(),
                        appPackage = NimAccessibilityService.instance?.currentPackage().orEmpty(),
                        language = store.language,
                        history = history.toList()
                    )
                    if (action == null) {
                        consecutiveErrors++
                        if (consecutiveErrors >= 3) break
                        delay(300)
                        continue@runAgent_loop
                    }
                    consecutiveErrors = 0
                    AgentBus.lastAction.value = action.describe()

                    if (action.type == "done") {
                        if (action.say.isNotBlank()) {
                            AgentBus.state.value = AgentState.SPEAKING
                            speaker?.speak(action.say)
                        }
                        history.add("assistant: ${action.say}")
                        continue@runAgent_loop
                    }
                    if (action.type == "wait") {
                        delay(action.ms.coerceIn(200, 4000).toLong())
                        continue@runAgent_loop
                    }
                    if (action.type == "speak") {
                        speaker?.speak(action.say)
                        continue@runAgent_loop
                    }

                    AgentBus.state.value = AgentState.ACTING
                    val ok = try {
                        NimAccessibilityService.instance?.execute(action) ?: false
                    } catch (e: Exception) {
                        AgentBus.addLog("Action error: ${e.message?.take(80)}")
                        ErrorReporter.record("Action", e.message ?: "Action failed", e)
                        false
                    }
                    AgentBus.addLog(if (ok) "Did: ${action.describe()}" else "Failed: ${action.describe()}")

                    actions++
                    delay(350)

                    if (action.say.isNotBlank()) {
                        AgentBus.state.value = AgentState.SPEAKING
                        speaker?.speak(action.say)
                    }
                    history.add("user: ${transcript.take(100)} -> ${action.describe()}")

                    if (actions >= MAX_ACTIONS) {
                        stopSession("Action limit reached (30)")
                        return
                    }
                    continue@runAgent_loop
                }

                // NVIDIA path (used only when Android recognizer is unavailable).
                AgentBus.state.value = AgentState.LISTENING
                val pcm = try {
                    withTimeoutOrNull(120_000) { audio?.nextUtterance() }
                } catch (_: Exception) {
                    null
                }
                if (pcm == null) continue@runAgent_loop
                AgentBus.state.value = AgentState.TRANSCRIBING
                val audioMs = pcm.size / 32
                AgentBus.addLog("ASR audio: ${pcm.size} bytes, ${audioMs} ms")
                var frameDeferred: kotlinx.coroutines.Deferred<com.nimdroid.capture.ScreenCapture.Frame?>? = null
                frameDeferred = scope.async(kotlinx.coroutines.Dispatchers.Default) {
                    capture?.awaitFrame(1200)
                }
                var text: String? = null
                transcribeLoop@ while (true) {
                    if (currentAsr == null) {
                        AgentBus.addLog("ASR failed on all candidates, switched to Android")
                        currentAsr?.close()
                        currentAsr = null
                        audio?.stop()
                        audio = null
                        useAndroid = true
                        text = null
                        break@transcribeLoop
                    }
                    var ok = false
                    var resultText = ""
                    var deadlineRetried = false
                    var internalRetries = 0
                    retryLoop@ while (true) {
                        try {
                            resultText = currentAsr!!.transcribe(pcm)
                            ok = true
                            break@retryLoop
                        } catch (e: Exception) {
                            val msg = e.message.orEmpty()
                            AgentBus.addLog("ASR error: ${msg.take(100)}")
                            ErrorReporter.record("ASR", msg, e)

                            val isServerFailure = msg.contains("failed to establish link to worker", true) ||
                                msg.contains("NOT_FOUND", true) ||
                                msg.contains("INTERNAL", true) ||
                                msg.contains("UNAVAILABLE", true)

                            if (msg.contains("NOT_FOUND", true)) {
                                val deadId = asrFunctionId
                                store.markAsrFunctionDead(deadId)
                                candidateQueue.removeAll { it.first == deadId }
                                if (store.asrFunctionId == deadId) {
                                    store.asrFunctionId = ""
                                    store.asrFunctionName = ""
                                }
                                AgentBus.addLog("ASR model not found; marked dead: $deadId")
                                break@retryLoop
                            }

                            // Retry the same model once only for a client-side timeout.
                            if (msg.contains("DEADLINE_EXCEEDED", true) && !isServerFailure) {
                                if (!deadlineRetried) {
                                    deadlineRetried = true
                                    AgentBus.addLog("ASR deadline exceeded; retrying same model")
                                    delay(500)
                                    continue@retryLoop
                                }
                                break@retryLoop
                            }

                            // Server-side failures: do not retry the same model.
                            if (isServerFailure) {
                                break@retryLoop
                            }

                            if (msg.contains("INTERNAL", true) || msg.contains("UNAVAILABLE", true)) {
                                // already handled as server failure above
                            }

                            break@retryLoop
                        }
                    }

                    if (ok) {
                        text = resultText
                        nvidiaFailuresInARow = 0
                        break@transcribeLoop
                    }

                    nvidiaFailuresInARow++
                    if (nvidiaFailuresInARow >= 2) {
                        AgentBus.addLog("NVIDIA ASR down, using Android only")
                        currentAsr?.close()
                        currentAsr = null
                        audio?.stop()
                        audio = null
                        useAndroid = true
                        text = null
                        break@transcribeLoop
                    }
                    if (candidateQueue.isNotEmpty()) {
                        while (candidateQueue.isNotEmpty() && store.isAsrFunctionDead(candidateQueue.first().first)) {
                            candidateQueue.removeFirst()
                        }
                        if (candidateQueue.isNotEmpty()) {
                            val (nid, nname) = candidateQueue.removeFirst()
                            AgentBus.addLog("ASR failed; trying next model: $nname | $nid")
                            openAsr(nid, nname)
                            delay(300)
                            continue@transcribeLoop
                        }
                    }
                    AgentBus.addLog("NVIDIA ASR down, using Android only")
                    currentAsr?.close()
                    currentAsr = null
                    audio?.stop()
                    audio = null
                    useAndroid = true
                    text = null
                    break@transcribeLoop
                }
                if (useAndroid && text == null) {
                    continue@runAgent_loop
                }
                if (text != null) {
                    AgentBus.addLog("ASR result: ${text.take(120)}")
                }
                text ?: continue@runAgent_loop
                AgentBus.partialTranscript.value = ""

                if (text.isBlank()) continue@runAgent_loop
                consecutiveErrors = 0
                AgentBus.transcript.value = text
                AgentBus.addLog("Heard: ${text.take(80)}")

                val fastCmd = FastCommandParser.parse(text, this@AgentService)
                if (fastCmd != null) {
                    AgentBus.addLog("Fast command: ${fastCommandName(fastCmd)}")
                    executeFastCommand(fastCmd)
                    speaker?.speak("تم")
                    delay(200)
                    continue@runAgent_loop
                }

                if (needsConfirmation(text)) {
                    speaker?.speak("This step can change or delete something. Say yes to continue.")
                    val confirmText = if (useAndroid || currentAsr == null) {
                        try { androidAsr.listenOnce(store.language) } catch (_: Exception) { "" }
                    } else {
                        val confirmPcm = withTimeoutOrNull(20_000) { audio?.nextUtterance() }
                        if (confirmPcm == null) "" else try { currentAsr?.transcribe(confirmPcm).orEmpty() } catch (_: Exception) { "" }
                    }
                    if (!isYes(confirmText)) {
                        speaker?.speak("Cancelled.")
                        AgentBus.addLog("Action cancelled by user")
                        continue@runAgent_loop
                    }
                }

                val frame = frameDeferred?.await() ?: capture?.awaitFrame(1200)
                if (frame == null) {
                    AgentBus.addLog("No screen frame")
                    delay(400)
                    continue@runAgent_loop
                }

                AgentBus.state.value = AgentState.THINKING
                val action = chat.decide(
                    transcript = text,
                    frame = frame,
                    uiTree = NimAccessibilityService.instance?.screenSummary().orEmpty(),
                    appPackage = NimAccessibilityService.instance?.currentPackage().orEmpty(),
                    language = store.language,
                    history = history.toList()
                )
                if (action == null) {
                    consecutiveErrors++
                    if (consecutiveErrors >= 3) break
                    delay(300)
                    continue@runAgent_loop
                }
                consecutiveErrors = 0
                AgentBus.lastAction.value = action.describe()

                if (action.type == "done") {
                    if (action.say.isNotBlank()) {
                        AgentBus.state.value = AgentState.SPEAKING
                        speaker?.speak(action.say)
                    }
                    history.add("assistant: ${action.say}")
                    continue@runAgent_loop
                }
                if (action.type == "wait") {
                    delay(action.ms.coerceIn(200, 4000).toLong())
                    continue@runAgent_loop
                }
                if (action.type == "speak") {
                    speaker?.speak(action.say)
                    continue@runAgent_loop
                }

                AgentBus.state.value = AgentState.ACTING
                val ok = try {
                    NimAccessibilityService.instance?.execute(action) ?: false
                } catch (e: Exception) {
                    AgentBus.addLog("Action error: ${e.message?.take(80)}")
                    ErrorReporter.record("Action", e.message ?: "Action failed", e)
                    false
                }
                AgentBus.addLog(if (ok) "Did: ${action.describe()}" else "Failed: ${action.describe()}")

                actions++
                delay(350)

                if (action.say.isNotBlank()) {
                    AgentBus.state.value = AgentState.SPEAKING
                    speaker?.speak(action.say)
                }
                history.add("user: ${text.take(100)} -> ${action.describe()}")

                if (actions >= MAX_ACTIONS) {
                    stopSession("Action limit reached (30)")
                    return
                }
            }
            if (!stopping) stopSession("Agent loop ended")
        } finally {
            currentAsr?.close()
        }
    }

    private fun fastCommandName(cmd: FastCommandParser.Command): String = when (cmd) {
        is FastCommandParser.Command.OpenApp -> "open_app:${cmd.label}"
        FastCommandParser.Command.Back -> "back"
        FastCommandParser.Command.Home -> "home"
        FastCommandParser.Command.Notifications -> "notifications"
        FastCommandParser.Command.VolumeUp -> "volume_up"
        FastCommandParser.Command.VolumeDown -> "volume_down"
    }

    private fun executeFastCommand(cmd: FastCommandParser.Command) {
        when (cmd) {
            is FastCommandParser.Command.OpenApp -> {
                if (cmd.packageName == "__camera_intent__") {
                    val i = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { startActivity(i) }
                } else {
                    val launch = packageManager.getLaunchIntentForPackage(cmd.packageName)
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { startActivity(launch) }
                    }
                }
            }
            FastCommandParser.Command.Back -> {
                NimAccessibilityService.instance?.performGlobalAction(
                    android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
                )
            }
            FastCommandParser.Command.Home -> {
                NimAccessibilityService.instance?.performGlobalAction(
                    android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
                )
            }
            FastCommandParser.Command.Notifications -> {
                NimAccessibilityService.instance?.performGlobalAction(
                    android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
                )
            }
            FastCommandParser.Command.VolumeUp -> {
                val am = getSystemService(AudioManager::class.java)
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            }
            FastCommandParser.Command.VolumeDown -> {
                val am = getSystemService(AudioManager::class.java)
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            }
        }
        AgentBus.lastAction.value = fastCommandName(cmd)
    }

    private fun needsConfirmation(text: String): Boolean {
        val lower = text.lowercase()
        return DESTRUCTIVE.any { lower.contains(it) }
    }

    private fun isYes(text: String): Boolean {
        val lower = text.lowercase().trim()
        return listOf("yes", "confirm", "ok", "okay", "نعم", "أكد", "oui").any { lower.contains(it) }
    }

    @Synchronized
    private fun stopSession(reason: String) {
        if (stopping) return
        stopping = true
        AgentBus.addLog(reason)
        sessionJob?.cancel()
        sessionJob = null
        overlayJob?.cancel()
        overlayJob = null

        audio?.stop()
        audio = null
        capture?.stop()
        capture = null
        try {
            projection?.unregisterCallback(projectionCallback)
            projection?.stop()
        } catch (_: Exception) {
        }
        projection = null
        speaker?.stop()
        speaker?.shutdown()
        speaker = null
        wakeLock?.let {
            if (it.isHeld) it.release()
        }
        wakeLock = null

        NimAccessibilityService.instance?.hideOverlay()
        AgentBus.stopRequest = null
        AgentBus.sessionActive.value = false
        AgentBus.state.value = AgentState.IDLE
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (!stopping) stopSession("Service destroyed")
        try {
            unregisterReceiver(screenOffReceiver)
        } catch (_: Exception) {
        }
        scope.cancel()
        super.onDestroy()
    }

    private fun startForegroundNow(text: String) {
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val type = if (Build.VERSION.SDK_INT >= 34) {
            var t = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            if (hasMic) t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            t
        } else if (Build.VERSION.SDK_INT >= 29) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            0
        }
        try {
            ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(text), type)
        } catch (e: Exception) {
            AgentBus.addLog("startForeground failed: ${e.message?.take(120)}")
            ErrorReporter.record("Foreground service", e.message ?: "startForeground failed", e)
            showToast("Foreground service failed: ${e.message?.take(80)}")
        }
        AgentBus.addLog("FGS promoted type=$type notificationActive=${isNotificationActive()}")
    }

    private fun isNotificationActive(): Boolean {
        return try {
            getSystemService(NotificationManager::class.java)?.activeNotifications?.any { it.id == NOTIF_ID } == true
        } catch (_: Exception) {
            false
        }
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this,
            11,
            Intent(this, AgentService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Nimdroid session")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .build()
    }

    private fun showToast(text: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(CHANNEL, "Nimdroid session", NotificationManager.IMPORTANCE_LOW)
        channel.setShowBadge(false)
        manager.createNotificationChannel(channel)
    }

    private fun labelFor(state: AgentState): String = when (state) {
        AgentState.LISTENING -> "Listening"
        AgentState.TRANSCRIBING -> "Hearing you"
        AgentState.THINKING -> "Thinking"
        AgentState.ACTING -> "Acting"
        AgentState.SPEAKING -> "Speaking"
        AgentState.ERROR -> "Error"
        AgentState.IDLE -> "Idle"
    }

    companion object {
        const val ACTION_START = "com.nimdroid.action.START"
        const val ACTION_STOP = "com.nimdroid.action.STOP"
        private const val EXTRA_RESULT_CODE = "result_code"
        private const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL = "nimdroid_session"
        private const val NOTIF_ID = 42
        private const val SESSION_CAP_MS = 10 * 60 * 1000L
        private const val MAX_ACTIONS = 30

        private val DESTRUCTIVE = listOf(
            "delete", "remove", "uninstall", "erase", "format",
            "buy", "pay", "purchase", "transfer", "send money",
            "call", "dial", "send", "post", "publish",
            "احذف", "امسح", "اشتر", "ادفع", "حول", "أرسل", "اتصل", "انشر"
        )

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, AgentService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_RESULT_DATA, data)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val request = AgentBus.stopRequest
            if (request != null) {
                request()
                return
            }
            runCatching {
                context.startService(
                    Intent(context, AgentService::class.java).setAction(ACTION_STOP)
                )
            }
        }
    }
}
