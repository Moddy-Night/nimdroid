package com.nimdroid

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.nimdroid.access.NimAccessibilityService
import com.nimdroid.agent.AgentBus
import com.nimdroid.agent.AgentState
import com.nimdroid.BuildConfig
import com.nimdroid.data.SettingsStore
import com.nimdroid.nvidia.NimChatClient
import com.nimdroid.service.AgentService
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) {
            // user denied; nothing else to do
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        requestMicrophoneIfNeeded()
        setContent {
            MaterialTheme {
                MainScreen()
            }
        }
    }

    private fun requestMicrophoneIfNeeded() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    @Composable
    fun MainScreen() {
        val sessionActive by AgentBus.sessionActive.collectAsState()
        val state by AgentBus.state.collectAsState()
        val transcript by AgentBus.transcript.collectAsState()
        val partial by AgentBus.partialTranscript.collectAsState()
        val lastAction by AgentBus.lastAction.collectAsState()
        val log by AgentBus.log.collectAsState()

        var showSettings by remember { mutableStateOf(false) }

        Scaffold(modifier = Modifier.fillMaxSize()) { padding ->
            Column(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    "Nimdroid ${BuildConfig.VERSION_NAME}",
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    if (sessionActive) "Session: ${state.name}" else "Session: idle",
                    color = if (sessionActive) Color(0xFF1B8A3D) else Color.Gray
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { startSession() }, enabled = !sessionActive) {
                        Text("Start")
                    }
                    Button(onClick = { AgentService.stop(this@MainActivity) }, enabled = sessionActive) {
                        Text("Stop")
                    }
                }

                if (transcript.isNotBlank()) {
                    Text("Heard: $transcript", fontWeight = FontWeight.Medium)
                }
                if (partial.isNotBlank()) {
                    Text("Live: $partial ...", color = Color(0xFF555555))
                }
                if (lastAction.isNotBlank()) {
                    Text("Last action: $lastAction", color = Color(0xFF1B5E8A))
                }

                Text("Log", fontWeight = FontWeight.Bold)
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(Color(0xFFF2F2F2))
                        .padding(8.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    for (line in log) {
                        Text(line, fontSize = 11.sp, color = Color(0xFF333333))
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { showSettings = true }) { Text("Settings") }
                    OutlinedButton(onClick = { openAccessibility() }) { Text("Accessibility") }
                }
            }
        }

        if (showSettings) {
            SettingsDialog(onDismiss = { showSettings = false })
        }

        LaunchedEffect(Unit) {
            AgentBus.state.collectLatest { /* no-op, drives recomposition */ }
        }
    }

    @Composable
    fun SettingsDialog(onDismiss: () -> Unit) {
        val store = remember { SettingsStore(this@MainActivity) }
        val scope = rememberCoroutineScope()
        var apiKey by remember { mutableStateOf(store.apiKey) }
        var visionModel by remember { mutableStateOf(store.visionModel) }
        var asrHost by remember { mutableStateOf(store.asrHost) }
        var language by remember { mutableStateOf(store.language) }
        var asrFunctionId by remember { mutableStateOf(store.asrFunctionId) }
        var asrFunctionName by remember { mutableStateOf(store.asrFunctionName) }
        var visionTestStatus by remember { mutableStateOf("") }

        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Settings") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = apiKey, onValueChange = { apiKey = it }, label = { Text("NVIDIA API key") })
                    OutlinedTextField(value = visionModel, onValueChange = { visionModel = it }, label = { Text("Vision model") })
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            scope.launch {
                                visionTestStatus = "Testing..."
                                visionTestStatus = NimChatClient.testModel(apiKey, visionModel)
                            }
                        }) { Text("Test model") }
                        if (visionTestStatus.isNotBlank()) {
                            Text(visionTestStatus, fontSize = 12.sp, color = Color.Gray)
                        }
                    }
                    OutlinedTextField(value = asrHost, onValueChange = { asrHost = it }, label = { Text("ASR host") })
                    OutlinedTextField(value = language, onValueChange = { language = it }, label = { Text("Language (ar/en/fr)") })
                    OutlinedTextField(value = asrFunctionId, onValueChange = { asrFunctionId = it }, label = { Text("ASR function id (blank = auto)") })
                    OutlinedTextField(value = asrFunctionName, onValueChange = { asrFunctionName = it }, label = { Text("ASR function name") })
                    Spacer(Modifier.height(4.dp))
                    Text("Dead function ids: ${store.deadAsrFunctionIds.size}", fontSize = 11.sp, color = Color.Gray)
                    TextButton(onClick = {
                        store.deadAsrFunctionIds = emptySet()
                        asrFunctionId = store.asrFunctionId
                    }) { Text("Clear dead ids") }
                    TextButton(onClick = {
                        store.asrFunctionId = ""
                        store.asrFunctionName = ""
                        asrFunctionId = ""
                        asrFunctionName = ""
                    }) { Text("Refresh function id") }
                }
            },
            confirmButton = {
                Button(onClick = {
                    store.apiKey = apiKey
                    store.visionModel = visionModel
                    store.asrHost = asrHost
                    store.language = language
                    store.asrFunctionId = asrFunctionId
                    store.asrFunctionName = asrFunctionName
                    onDismiss()
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
        )
    }

    private fun startSession() {
        if (!NimAccessibilityService.isConnected()) {
            openAccessibility()
            return
        }
        val projectionManager = getSystemService(android.media.projection.MediaProjectionManager::class.java)
        val intent = projectionManager.createScreenCaptureIntent()
        screenCaptureLauncher.launch(intent)
    }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            AgentService.start(this, result.resultCode, result.data!!)
        }
    }

    private fun openAccessibility() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }
}
