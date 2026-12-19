package com.nimdroid

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.nimdroid.agent.AgentBus
import com.nimdroid.agent.AgentState
import com.nimdroid.data.SettingsStore
import com.nimdroid.service.AgentService
import com.nimdroid.debug.ErrorReporter

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            ErrorReporter.record("Uncaught exception", e.message ?: "crash", e)
            prev?.uncaughtException(t, e)
        }
        setContent {
            NimdroidTheme {
                NimdroidApp(this)
            }
        }
    }
}

@Composable
private fun NimdroidTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFF76B900),
            onPrimary = Color(0xFF0B0E14),
            background = Color(0xFF0B0E14),
            onBackground = Color(0xFFE7EBF3),
            surface = Color(0xFF151A23),
            onSurface = Color(0xFFE7EBF3),
            secondary = Color(0xFF9AA6B8)
        ),
        content = content
    )
}

@Composable
private fun NimdroidApp(activity: ComponentActivity) {
    val context = activity
    val store = remember { SettingsStore(context) }

    var onboarded by remember { mutableStateOf(store.onboardingDone) }
    var settingsOpen by remember { mutableStateOf(false) }
    var micGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var accessEnabled by remember { mutableStateOf(isAccessibilityEnabled(context)) }
    var notificationsGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var batteryGranted by remember { mutableStateOf(isBatteryUnrestricted(context)) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                micGranted = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                accessEnabled = isAccessibilityEnabled(context)
                notificationsGranted = Build.VERSION.SDK_INT < 33 ||
                    ContextCompat.checkSelfPermission(
                        context, Manifest.permission.POST_NOTIFICATIONS
                    ) == PackageManager.PERMISSION_GRANTED
                batteryGranted = isBatteryUnrestricted(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val projectionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            // Only start after the consent result is received.
            AgentService.start(context, result.resultCode, data)
            if (store.minimizeAfterStart) activity.moveTaskToBack(true)
        } else {
            // User cancelled or denied: do not start a session.
            com.nimdroid.agent.AgentBus.addLog("Screen capture cancelled")
            ErrorReporter.record("Screen capture", "Screen capture cancelled")
            toast(context, "Screen capture cancelled")
            // Make sure no stale service keeps running.
            AgentService.stop(context)
        }
    }

    val micLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        micGranted = granted
        if (!granted) toast(context, "Microphone permission is needed")
    }

    val notificationsLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> notificationsGranted = granted }

    val startSession = {
        when {
            store.apiKey.isBlank() -> {
                toast(context, "Add your NVIDIA API key first")
                settingsOpen = true
            }

            !accessEnabled -> {
                toast(context, "Turn on Nimdroid Control in Accessibility")
                openAccessibilitySettings(context)
            }

            !micGranted -> micLauncher.launch(Manifest.permission.RECORD_AUDIO)

            else -> {
                if (!notificationsGranted && Build.VERSION.SDK_INT >= 33) {
                    notificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                val manager = context.getSystemService(MediaProjectionManager::class.java)
                projectionLauncher.launch(manager.createScreenCaptureIntent())
            }
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when {
            !onboarded -> OnboardingScreen {
                store.onboardingDone = true
                onboarded = true
            }

            settingsOpen -> SettingsScreen(
                store = store,
                micGranted = micGranted,
                accessEnabled = accessEnabled,
                batteryGranted = batteryGranted,
                onMicClick = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                onAccessibilityClick = { openAccessibilitySettings(context) },
                onBatteryClick = {
                    if (!isBatteryUnrestricted(context)) {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                                    .setData(Uri.parse("package:${context.packageName}"))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }.onFailure {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                    } else {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                },
                onClose = { settingsOpen = false }
            )

            else -> SessionScreen(
                store = store,
                micGranted = micGranted,
                accessEnabled = accessEnabled,
                onStart = startSession,
                onSettings = { settingsOpen = true },
                onAccessibilityClick = { openAccessibilitySettings(context) }
            )
        }
    }
}

@Composable
private fun SessionScreen(
    store: SettingsStore,
    micGranted: Boolean,
    accessEnabled: Boolean,
    onStart: () -> Unit,
    onSettings: () -> Unit,
    onAccessibilityClick: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val active by AgentBus.sessionActive.collectAsState()
    val state by AgentBus.state.collectAsState()
    val transcript by AgentBus.transcript.collectAsState()
    val lastAction by AgentBus.lastAction.collectAsState()
    val log by AgentBus.log.collectAsState()
    val latestError by ErrorReporter.latest.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("Nimdroid", fontSize = 30.sp, fontWeight = FontWeight.Bold)
                Text(
                    "NVIDIA NIM voice agent",
                    color = MaterialTheme.colorScheme.secondary,
                    fontSize = 13.sp
                )
            }
            TextButton(onClick = onSettings) { Text("Settings") }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(10.dp)
                            .background(stateColor(state), CircleShape)
                    )
                    Spacer(Modifier.size(10.dp))
                    Text(
                        if (active) stateLabel(state) else "Ready",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Text(
                    if (active) "Screen and microphone are shared with NVIDIA." else
                        "Nothing is captured until you press Start.",
                    color = MaterialTheme.colorScheme.secondary,
                    fontSize = 13.sp
                )
            }
        }

        if (store.apiKey.isBlank()) {
            WarningCard("No API key. Open Settings and paste your NVIDIA key (nvapi-...).")
        }
        if (!accessEnabled) {
            WarningCard("Accessibility is off. Turn on Nimdroid Control.") {
                TextButton(onClick = onAccessibilityClick) { Text("Open") }
            }
        }
        if (!micGranted) {
            WarningCard("Microphone permission is missing.")
        }

        Button(
            onClick = { if (active) AgentService.stop(context) else onStart() },
            modifier = Modifier
                .fillMaxWidth()
                .height(66.dp),
            shape = RoundedCornerShape(20.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (active) Color(0xFFFF5252) else Color(0xFF76B900),
                contentColor = if (active) Color.White else Color(0xFF0B0E14)
            )
        ) {
            Text(
                if (active) "STOP" else "START",
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
        }

        if (transcript.isNotBlank()) {
            InfoCard("Last transcript", transcript)
        }
        if (lastAction.isNotBlank()) {
            InfoCard("Last action", lastAction)
        }
        if (log.isNotEmpty()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Activity", fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary)
                    log.takeLast(6).forEach {
                        Text(
                            it,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            color = Color(0xFFB8C2D4)
                        )
                    }
                }
            }
        }

        if (latestError != null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF2A1D00)),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Last error", fontSize = 12.sp, color = Color(0xFFFFB74D))
                    Text(latestError?.message ?: "", fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = { ErrorReporter.copyToClipboard(context) }) {
                            Text("Copy error report")
                        }
                        OutlinedButton(onClick = { ErrorReporter.share(context) }) {
                            Text("Share report")
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(4.dp))
        Text(
            "Session limit: 10 minutes or 30 actions. Stop ends screen sharing at once.",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.secondary
        )
    }
}

@Composable
private fun InfoCard(title: String, body: String) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary)
            Text(body, fontSize = 15.sp)
        }
    }
}

@Composable
private fun WarningCard(text: String, action: (@Composable () -> Unit)? = null) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF2A1D00)),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(text, fontSize = 13.sp, color = Color(0xFFFFD180), modifier = Modifier.weight(1f))
            action?.invoke()
        }
    }
}

@Composable
private fun OnboardingScreen(onContinue: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Spacer(Modifier.height(24.dp))
        Text("Nimdroid", fontSize = 34.sp, fontWeight = FontWeight.Bold)
        Text(
            "A voice assistant for your phone. It watches the screen, then taps, scrolls and types for you.",
            fontSize = 17.sp
        )
        Bullet("You speak. NVIDIA turns your voice into text.")
        Bullet("It looks at one screenshot and picks one small action.")
        Bullet("Your phone runs the action through Accessibility.")
        Bullet("The reply is spoken in your language.")
        Spacer(Modifier.height(8.dp))
        Text("What leaves your phone", fontWeight = FontWeight.SemiBold)
        Text(
            "During a session only: microphone audio, screenshots, and screen text go to NVIDIA. " +
                "They do not go to the app author. No account is needed. Nothing is saved on disk.",
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.secondary
        )
        Text("What Nimdroid cannot do", fontWeight = FontWeight.SemiBold)
        Text(
            "It cannot read secure windows such as banking apps. It can make mistakes. " +
                "Keep the phone where you can stop it. Sessions end after 10 minutes.",
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.secondary
        )
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = onContinue,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            shape = RoundedCornerShape(18.dp)
        ) {
            Text("I understand", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }
        Text(
            "MIT licence. Inspired by Joyride. Not affiliated with NVIDIA or OpenAI.",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.secondary
        )
    }
}

@Composable
private fun Bullet(text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Text("•  ", color = Color(0xFF76B900), fontSize = 16.sp)
        Text(text, fontSize = 15.sp)
    }
}

@Composable
private fun SettingsScreen(
    store: SettingsStore,
    micGranted: Boolean,
    accessEnabled: Boolean,
    batteryGranted: Boolean,
    onMicClick: () -> Unit,
    onAccessibilityClick: () -> Unit,
    onBatteryClick: () -> Unit,
    onClose: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var apiKey by remember { mutableStateOf(store.apiKey) }
    var model by remember { mutableStateOf(store.visionModel) }
    var functionId by remember { mutableStateOf(store.asrFunctionId) }
    var cachedModel by remember { mutableStateOf(store.asrFunctionName) }
    var refreshStatus by remember { mutableStateOf("") }
    var detectedCandidates by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var host by remember { mutableStateOf(store.asrHost) }
    var language by remember { mutableStateOf(store.language) }
    var minimize by remember { mutableStateOf(store.minimizeAfterStart) }
    var character3d by remember { mutableStateOf(store.character3d) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Settings", fontSize = 26.sp, fontWeight = FontWeight.Bold)
            TextButton(onClick = onClose) { Text("Close") }
        }

        Text("NVIDIA API key", fontWeight = FontWeight.SemiBold)
        OutlinedTextField(
            value = apiKey,
            onValueChange = { apiKey = it.trim() },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("nvapi-...") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
        )
        Text(
            "Get a free key at build.nvidia.com. The key is stored encrypted on this phone only.",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.secondary
        )

        Text("Answer language", fontWeight = FontWeight.SemiBold)
        listOf(
            listOf("auto" to "Auto", "ar" to "Arabic"),
            listOf("en" to "English", "fr" to "French")
        ).forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                rowItems.forEach { (code, label) ->
                    if (language == code) {
                        Button(onClick = { language = code }, modifier = Modifier.weight(1f)) {
                            Text(label)
                        }
                    } else {
                        OutlinedButton(onClick = { language = code }, modifier = Modifier.weight(1f)) {
                            Text(label)
                        }
                    }
                }
            }
        }
        Text(
            "Auto lets Whisper detect the spoken language. Arabic uses ar.",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.secondary
        )

        OutlinedTextField(
            value = model,
            onValueChange = { model = it.trim() },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Vision model") },
            singleLine = true
        )

        OutlinedTextField(
            value = functionId,
            onValueChange = { functionId = it.trim() },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("ASR function ID (Whisper large-v3)") },
            singleLine = true
        )
        if (cachedModel.isNotBlank()) {
            Text(
                "Cached model: $cachedModel",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.secondary
            )
        }
        if (detectedCandidates.isNotEmpty()) {
            Text(
                "Detected ASR models: ${detectedCandidates.size}",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
            detectedCandidates.forEach { (id, name) ->
                OutlinedButton(
                    onClick = {
                        functionId = id
                        cachedModel = name
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Use: $name", fontSize = 12.sp)
                }
            }
        }
        Button(
            onClick = {
                if (apiKey.isBlank()) {
                    toast(context, "Add your NVIDIA API key first")
                    return@Button
                }
                refreshStatus = "Looking up..."
                scope.launch {
                    val result = try {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            com.nimdroid.nvidia.NvidiaFunctionLookup.lookup(apiKey, store.asrHost)
                        }
                    } catch (e: Exception) {
                        refreshStatus = "Lookup failed: ${e.message?.take(80) ?: "unknown"}"
                        com.nimdroid.debug.ErrorReporter.record(
                            "ASR",
                            "Function lookup failed: ${e.message ?: "unknown"}",
                            e
                        )
                        null
                    }
                    if (result == null) {
                        // already set
                    } else {
                        detectedCandidates = result.candidates
                        if (result.found) {
                            functionId = result.id!!
                            cachedModel = result.name.orEmpty()
                            store.asrFunctionId = result.id
                            store.asrFunctionName = result.name.orEmpty()
                            refreshStatus = "Found: ${result.name} (${result.id}) [HTTP ${result.httpStatus}, ${result.totalCount} functions]"
                            toast(context, "Found ${result.name}")
                        } else {
                            val diag = "HTTP ${result.httpStatus}, ${result.totalCount} functions, " +
                                "matched: ${result.matchedNames.joinToString().ifBlank { "none" }}"
                            refreshStatus = "${result.error} ($diag)"
                            com.nimdroid.debug.ErrorReporter.record("ASR", result.error ?: "No ASR function found")
                            com.nimdroid.agent.AgentBus.addLog("ASR lookup: ${result.error} ($diag)")
                            if (result.bodyPreview.isNotBlank()) {
                                com.nimdroid.agent.AgentBus.addLog("Response: ${result.bodyPreview.take(120)}")
                            }
                            result.matchedLines.forEach { line ->
                                com.nimdroid.agent.AgentBus.addLog("ASR func: $line")
                            }
                            toast(context, "No ASR function found")
                        }
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Refresh function ID")
        }
        if (refreshStatus.isNotBlank()) {
            Text(
                refreshStatus,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.secondary
            )
        }

        OutlinedTextField(
            value = host,
            onValueChange = { host = it.trim() },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("ASR gRPC host") },
            singleLine = true
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Minimize app after Start", fontSize = 15.sp)
            Switch(checked = minimize, onCheckedChange = { minimize = it })
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("3D character", fontSize = 15.sp)
                Text(
                    "Floating mascot in the overlay. Falls back to the text pill if the phone cannot render it.",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
            Switch(checked = character3d, onCheckedChange = { character3d = it })
        }

        Button(
            onClick = {
                store.apiKey = apiKey
                store.visionModel = model
                store.asrFunctionId = functionId
                store.asrFunctionName = cachedModel
                store.asrHost = host
                store.language = language
                store.minimizeAfterStart = minimize
                store.character3d = character3d
                onClose()
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(16.dp)
        ) {
            Text("Save", fontWeight = FontWeight.SemiBold)
        }

        Spacer(Modifier.height(6.dp))
        Text("Permissions", fontSize = 18.sp, fontWeight = FontWeight.Bold)

        PermissionRow(
            title = "Microphone",
            ok = micGranted,
            button = "Grant",
            onClick = onMicClick
        )
        PermissionRow(
            title = "Accessibility (Nimdroid Control)",
            ok = accessEnabled,
            button = "Open",
            onClick = onAccessibilityClick
        )
        PermissionRow(
            title = "Battery: allow background use",
            ok = batteryGranted,
            button = "Open",
            onClick = onBatteryClick
        )
        Text(
            if (batteryGranted) "Granted: background use is unrestricted."
            else "Not granted. Open Battery settings and choose Unrestricted (or allow background use). Some phones call this Allow background activity.",
            fontSize = 12.sp,
            color = if (batteryGranted) Color(0xFF76B900) else Color(0xFFFFB74D)
        )
        Text(
            "Screen capture is asked again each time you press Start. That is an Android 14+ rule.",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.secondary
        )

        Spacer(Modifier.height(6.dp))
        Text("Error report", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Text(
            "Copy or share the last error details, app version, device info and the activity log.",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.secondary
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = { ErrorReporter.copyToClipboard(context) },
                modifier = Modifier.weight(1f)
            ) { Text("Copy error report") }
            OutlinedButton(
                onClick = { ErrorReporter.share(context) },
                modifier = Modifier.weight(1f)
            ) { Text("Share report") }
        }

        Spacer(Modifier.height(10.dp))
        Text(
            "Nimdroid sends data only to integrate.api.nvidia.com and grpc.nvcf.nvidia.com. " +
                "There is no Nimdroid server.",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.secondary
        )
    }
}

@Composable
private fun PermissionRow(title: String, ok: Boolean, button: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp)
            Text(
                if (ok) "Granted" else "Not granted",
                fontSize = 12.sp,
                color = if (ok) Color(0xFF76B900) else Color(0xFFFFB74D)
            )
        }
        OutlinedButton(onClick = onClick) { Text(button) }
    }
}

private fun stateLabel(state: AgentState): String = when (state) {
    AgentState.IDLE -> "Ready"
    AgentState.LISTENING -> "Listening"
    AgentState.TRANSCRIBING -> "Hearing you"
    AgentState.THINKING -> "Thinking"
    AgentState.ACTING -> "Acting"
    AgentState.SPEAKING -> "Speaking"
    AgentState.ERROR -> "Error"
}

private fun stateColor(state: AgentState): Color = when (state) {
    AgentState.IDLE -> Color(0xFF7A8699)
    AgentState.LISTENING -> Color(0xFF76B900)
    AgentState.TRANSCRIBING -> Color(0xFF4FC3F7)
    AgentState.THINKING -> Color(0xFFFFB74D)
    AgentState.ACTING -> Color(0xFF9575CD)
    AgentState.SPEAKING -> Color(0xFF4DD0E1)
    AgentState.ERROR -> Color(0xFFFF5252)
}

private fun isBatteryUnrestricted(context: Context): Boolean {
    return try {
        val pm = context.getSystemService(PowerManager::class.java)
        pm?.isIgnoringBatteryOptimizations(context.packageName) == true
    } catch (_: Exception) {
        false
    }
}

private fun isAccessibilityEnabled(context: Context): Boolean {
    val manager = context.getSystemService(AccessibilityManager::class.java) ?: return false
    return manager.getEnabledAccessibilityServiceList(
        android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK
    ).any { it.resolveInfo?.serviceInfo?.packageName == context.packageName }
}

private fun openAccessibilitySettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

private fun toast(context: Context, text: String) {
    Toast.makeText(context, text, Toast.LENGTH_LONG).show()
}
