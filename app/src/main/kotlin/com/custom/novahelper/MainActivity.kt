package com.custom.novahelper

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent {
      MaterialTheme(colorScheme = darkColorScheme()) {
        NovaHelperScreen()
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NovaHelperScreen() {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val configStore = remember { ApiConfigStore(context) }

  var refreshTick by remember { mutableIntStateOf(0) }
  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) refreshTick++
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  val accessibilityConnected by NovaScreenService.isConnected.collectAsState()
  val overlayRunning by NovaOverlayService.isRunning.collectAsState()
  val overlayStatus by NovaOverlayService.statusMessage.collectAsState()

  val canDrawOverlay = remember(refreshTick) { Settings.canDrawOverlays(context) }
  var hasMicPermission by remember(refreshTick) {
    mutableStateOf(
      ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED
    )
  }
  var hasNotificationPermission by remember(refreshTick) {
    mutableStateOf(
      Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED
    )
  }

  val micLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestPermission()
  ) { granted -> hasMicPermission = granted }

  val notifLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestPermission()
  ) { granted -> hasNotificationPermission = granted }

  var selectedBackend by remember { mutableStateOf(configStore.getSelectedBackend()) }
  var apiKeyInput by remember(selectedBackend) {
    mutableStateOf(configStore.getApiKey(selectedBackend))
  }
  var modelInput by remember(selectedBackend) {
    mutableStateOf(configStore.getModel(selectedBackend))
  }
  var showKey by remember { mutableStateOf(false) }
  var ttsEnabled by remember { mutableStateOf(configStore.isTtsEnabled()) }
  var feedbackBanner by remember { mutableStateOf<String?>(null) }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text("NovaHelper", fontWeight = FontWeight.SemiBold)
            Text(
              "Voice Screen Assistant",
              style = MaterialTheme.typography.labelMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      )
    }
  ) { innerPadding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
        .padding(horizontal = 16.dp)
        .verticalScroll(rememberScrollState()),
      verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      Spacer(Modifier.height(4.dp))

      // Overlay Control Card
      Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
      ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text("Floating Trigger", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
          Text(
            "Status: $overlayStatus",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
              onClick = {
                if (!canDrawOverlay) {
                  val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}"),
                  )
                  context.startActivity(intent)
                  return@Button
                }
                val serviceIntent = Intent(context, NovaOverlayService::class.java)
                if (overlayRunning) {
                  context.stopService(serviceIntent)
                } else {
                  ContextCompat.startForegroundService(context, serviceIntent)
                }
              },
              modifier = Modifier.weight(1f),
            ) {
              Text(if (overlayRunning) "Stop Floating Button" else "Start Floating Button")
            }
          }
        }
      }

      // Permissions Card
      Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text("Permissions & Accessibility", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

          PermissionActionRow(
            label = "Accessibility Service",
            granted = accessibilityConnected,
            actionLabel = "Open Settings",
            onAction = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
          )

          PermissionActionRow(
            label = "Draw Over Other Apps",
            granted = canDrawOverlay,
            actionLabel = "Allow Overlay",
            onAction = {
              context.startActivity(
                Intent(
                  Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                  Uri.parse("package:${context.packageName}"),
                )
              )
            },
          )

          PermissionActionRow(
            label = "Microphone (Voice Input)",
            granted = hasMicPermission,
            actionLabel = "Grant Mic",
            onAction = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
          )

          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PermissionActionRow(
              label = "Notifications",
              granted = hasNotificationPermission,
              actionLabel = "Allow",
              onAction = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
            )
          }
        }
      }

      // LLM Settings Card
      Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
          Text("LLM Provider Settings", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            LlmBackend.entries.forEach { backend ->
              FilterChip(
                selected = backend == selectedBackend,
                onClick = {
                  selectedBackend = backend
                  configStore.setSelectedBackend(backend)
                  feedbackBanner = "Switched active backend to ${backend.label}"
                },
                label = { Text(backend.label) },
              )
            }
          }

          OutlinedTextField(
            value = apiKeyInput,
            onValueChange = { apiKeyInput = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("${selectedBackend.label} API Key") },
            singleLine = true,
            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
              TextButton(onClick = { showKey = !showKey }) {
                Text(if (showKey) "Hide" else "Show")
              }
            },
          )

          OutlinedTextField(
            value = modelInput,
            onValueChange = { modelInput = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Model ID") },
            placeholder = { Text(selectedBackend.defaultModel) },
            singleLine = true,
          )

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text("Voice Feedback (TTS)", style = MaterialTheme.typography.bodyLarge)
            Switch(
              checked = ttsEnabled,
              onCheckedChange = { enabled ->
                ttsEnabled = enabled
                configStore.setTtsEnabled(enabled)
              },
            )
          }

          Button(
            onClick = {
              configStore.setSelectedBackend(selectedBackend)
              configStore.setApiKey(selectedBackend, apiKeyInput)
              configStore.setModel(selectedBackend, modelInput)
              feedbackBanner = "Saved ${selectedBackend.label} settings."
            },
            modifier = Modifier.fillMaxWidth(),
          ) {
            Text("Save Provider Settings")
          }

          feedbackBanner?.let { msg ->
            Text(
              msg,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.primary,
            )
          }
        }
      }

      Spacer(Modifier.height(16.dp))
    }
  }
}

@Composable
private fun PermissionActionRow(
  label: String,
  granted: Boolean,
  actionLabel: String,
  onAction: () -> Unit,
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f)) {
      Text(label, style = MaterialTheme.typography.bodyLarge)
      Text(
        text = if (granted) "Ready" else "Required",
        style = MaterialTheme.typography.labelMedium,
        color = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
      )
    }
    OutlinedButton(onClick = onAction) {
      Text(if (granted) "Manage" else actionLabel)
    }
  }
}
