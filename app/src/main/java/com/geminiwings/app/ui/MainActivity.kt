package com.geminiwings.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.geminiwings.app.agent.AgentRuntime
import com.geminiwings.app.data.AgentState
import com.geminiwings.app.data.LogLevel
import com.geminiwings.app.data.Prefs
import com.geminiwings.app.data.VisionMode
import com.geminiwings.app.service.WingsAccessibilityService

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF6366F1),
                    secondary = Color(0xFF818CF8),
                    background = Color(0xFF0F111A),
                    surface = Color(0xFF1A1D2B)
                )
            ) {
                GeminiWingsScreen(prefs)
            }
        }
    }
}

@Composable
private fun GeminiWingsScreen(prefs: Prefs) {
    val context = LocalContext.current
    val serviceConnected by AgentRuntime.serviceConnected.collectAsState()
    val overlayVisible by AgentRuntime.overlayVisible.collectAsState()
    val agentState by AgentRuntime.state.collectAsState()
    val logs by AgentRuntime.logs.collectAsState()

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val micLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
        if (!granted) {
            Toast.makeText(context, "Microphone permission is needed for voice commands.", Toast.LENGTH_SHORT).show()
        }
    }

    var apiKey by remember { mutableStateOf(prefs.apiKey) }
    var showApiKey by remember { mutableStateOf(false) }
    var model by remember { mutableStateOf(prefs.model) }
    var visionMode by remember { mutableStateOf(prefs.visionMode) }
    var maxSteps by remember { mutableFloatStateOf(prefs.maxSteps.toFloat()) }
    var blockedApps by remember { mutableStateOf(prefs.blockedPackagesRaw) }
    var speakStatus by remember { mutableStateOf(prefs.speakStatus) }
    var textCommand by remember { mutableStateOf("") }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "GeminiWings",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            Text(
                text = "Voice-guided phone agent powered by Gemini",
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFF94A3B8)
            )

            // Setup & Controls
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Setup & Controls", fontWeight = FontWeight.SemiBold, color = Color.White)

                    StatusRow("Accessibility Service", if (serviceConnected) "Connected" else "Off", serviceConnected)
                    OutlinedButton(
                        onClick = {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (serviceConnected) "Open Accessibility Settings" else "Enable Accessibility Service")
                    }

                    StatusRow("Microphone Permission", if (hasMicPermission) "Granted" else "Missing", hasMicPermission)
                    if (!hasMicPermission) {
                        OutlinedButton(
                            onClick = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Grant Microphone Permission")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                val svc = WingsAccessibilityService.instance
                                if (svc == null) {
                                    Toast.makeText(context, "Enable Accessibility Service first.", Toast.LENGTH_SHORT).show()
                                } else {
                                    svc.toggleOverlay()
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (overlayVisible) "Hide Pill" else "Show Pill")
                        }

                        if (agentState !is AgentState.Idle) {
                            Button(
                                onClick = { WingsAccessibilityService.instance?.stopAgent() },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626))
                            ) {
                                Text("STOP")
                            }
                        }
                    }
                }
            }

            // Quick Text Command Tester
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Test with Text Command", fontWeight = FontWeight.SemiBold, color = Color.White)
                    OutlinedTextField(
                        value = textCommand,
                        onValueChange = { textCommand = it },
                        label = { Text("e.g. Open Chrome and search Pixel 8") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            val svc = WingsAccessibilityService.instance
                            when {
                                svc == null -> Toast.makeText(context, "Enable Accessibility Service first.", Toast.LENGTH_SHORT).show()
                                textCommand.isBlank() -> Toast.makeText(context, "Enter a command first.", Toast.LENGTH_SHORT).show()
                                else -> {
                                    svc.runTextCommand(textCommand)
                                    textCommand = ""
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Run Command")
                    }
                }
            }

            // Gemini Configuration
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Gemini Settings", fontWeight = FontWeight.SemiBold, color = Color.White)

                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = { Text("Gemini API Key") },
                        singleLine = true,
                        visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            TextButton(onClick = { showApiKey = !showApiKey }) {
                                Text(if (showApiKey) "Hide" else "Show")
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = model,
                        onValueChange = { model = it },
                        label = { Text("Model") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Text("Vision Mode", color = Color(0xFFCBD5E1), fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        VisionMode.entries.forEach { mode ->
                            FilterChip(
                                selected = visionMode == mode,
                                onClick = { visionMode = mode },
                                label = { Text(mode.label) }
                            )
                        }
                    }

                    Text(
                        text = "Max steps per task: ${maxSteps.toInt()}",
                        color = Color(0xFFCBD5E1),
                        fontSize = 13.sp
                    )
                    Slider(
                        value = maxSteps,
                        onValueChange = { maxSteps = it },
                        valueRange = 5f..40f,
                        steps = 6
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Speak final summary", color = Color(0xFFCBD5E1))
                        Switch(checked = speakStatus, onCheckedChange = { speakStatus = it })
                    }

                    OutlinedTextField(
                        value = blockedApps,
                        onValueChange = { blockedApps = it },
                        label = { Text("Blocked app keywords (comma-separated)") },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Button(
                        onClick = {
                            prefs.apiKey = apiKey
                            prefs.model = model
                            prefs.visionMode = visionMode
                            prefs.maxSteps = maxSteps.toInt()
                            prefs.blockedPackagesRaw = blockedApps
                            prefs.speakStatus = speakStatus
                            Toast.makeText(context, "Settings saved.", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Save Settings")
                    }
                }
            }

            // Live Log Viewer
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Execution Log", fontWeight = FontWeight.SemiBold, color = Color.White)
                        TextButton(onClick = { AgentRuntime.clearLogs() }) {
                            Text("Clear")
                        }
                    }

                    if (logs.isEmpty()) {
                        Text(
                            text = "No events yet. Enable the service and run a command.",
                            color = Color(0xFF64748B),
                            fontSize = 12.sp
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 120.dp, max = 280.dp)
                                .background(Color(0xFF0B0D14), RoundedCornerShape(8.dp))
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            items(logs.reversed()) { entry ->
                                val color = when (entry.level) {
                                    LogLevel.INFO -> Color(0xFFCBD5E1)
                                    LogLevel.ACTION -> Color(0xFF818CF8)
                                    LogLevel.WARN -> Color(0xFFFCD34D)
                                    LogLevel.ERROR -> Color(0xFFFCA5A5)
                                }
                                Text(
                                    text = "${entry.timestamp} [${entry.level}] ${entry.message}",
                                    color = color,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun StatusRow(label: String, status: String, ok: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = Color(0xFFCBD5E1), fontSize = 14.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = status,
                color = if (ok) Color(0xFF4ADE80) else Color(0xFFFCA5A5),
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp
            )
        }
    }
}
