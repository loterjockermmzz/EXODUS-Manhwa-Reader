package com.example.exodaus

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.example.exodaus.ui.theme.ExodausTheme
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ExodausTheme {
                ReaderHome()
            }
        }
    }
}

private const val PREF_NOTIFICATIONS_ASKED = "notifications_permission_asked"
private const val POST_NOTIFICATIONS_PERMISSION = "android.permission.POST_NOTIFICATIONS"

@Composable
private fun ReaderHome() {
    val context = LocalContext.current
    val preferences = remember {
        context.getSharedPreferences(ReaderService.PREFERENCES, Context.MODE_PRIVATE)
    }
    var readingSpeed by remember {
        mutableFloatStateOf(preferences.getFloat(ReaderService.PREF_SPEED, 1.0f))
    }
    var selectedVoice by remember {
        mutableStateOf(preferences.getString(ReaderService.PREF_VOICE, null).orEmpty())
    }
    var sourceLanguage by remember {
        mutableStateOf(ReaderLanguage.fromStorage(preferences.getString(ReaderService.PREF_LANGUAGE, null)))
    }
    var translationEnabled by remember {
        mutableStateOf(preferences.getBoolean(ReaderService.PREF_TRANSLATION, false))
    }
    var voices by remember { mutableStateOf<List<Voice>>(emptyList()) }
    var shouldLoadVoices by remember { mutableStateOf(false) }
    var status by rememberSaveable { mutableStateOf("Ready to read") }
    var recognizedText by remember { mutableStateOf("") }
    var isRunning by rememberSaveable { mutableStateOf(false) }
    var isPaused by rememberSaveable { mutableStateOf(false) }
    var notificationWarning by rememberSaveable { mutableStateOf("") }
    var notificationPermissionPermanentlyDenied by rememberSaveable { mutableStateOf(false) }
    var showNotificationRationale by rememberSaveable { mutableStateOf(false) }
    var showNotificationSettings by rememberSaveable { mutableStateOf(false) }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                status = intent?.getStringExtra(ReaderService.EXTRA_STATUS) ?: "Reading"
                intent?.getStringExtra(ReaderService.EXTRA_RECOGNIZED_TEXT)?.let { recognizedText = it }
                isRunning = intent?.getBooleanExtra(ReaderService.EXTRA_RUNNING, false) ?: false
                isPaused = intent?.getBooleanExtra(ReaderService.EXTRA_PAUSED, false) ?: false
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(ReaderService.ACTION_STATUS),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        onDispose { context.unregisterReceiver(receiver) }
    }

    DisposableEffect(context, shouldLoadVoices) {
        if (!shouldLoadVoices || voices.isNotEmpty()) {
            onDispose { }
        } else {
            lateinit var engine: TextToSpeech
            val voiceLoader = Executors.newSingleThreadExecutor()
            val mainHandler = Handler(Looper.getMainLooper())
            engine = TextToSpeech(context) { result ->
                if (result == TextToSpeech.SUCCESS) {
                    voiceLoader.execute {
                        val availableVoices = runCatching {
                            engine.voices?.filterNot { it.isNetworkConnectionRequired }
                                ?.sortedBy { it.locale.displayName + it.name }.orEmpty()
                        }.getOrDefault(emptyList())
                        mainHandler.post { voices = availableVoices }
                    }
                }
            }
            onDispose {
                voiceLoader.shutdownNow()
                engine.shutdown()
            }
        }
    }

    val projectionManager = remember {
        context.getSystemService(MediaProjectionManager::class.java)
    }
    val capturePermission = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val serviceIntent = Intent(context, ReaderService::class.java).apply {
                action = ReaderService.ACTION_START
                putExtra(ReaderService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ReaderService.EXTRA_RESULT_DATA, data)
                putExtra(ReaderService.EXTRA_SPEED, readingSpeed)
                putExtra(ReaderService.EXTRA_VOICE, selectedVoice)
                putExtra(ReaderService.EXTRA_LANGUAGE, sourceLanguage.name)
                putExtra(ReaderService.EXTRA_TRANSLATION, translationEnabled)
            }
            try {
                ContextCompat.startForegroundService(context, serviceIntent)
                status = "Starting screen reader…"
                isRunning = true
                isPaused = false
            } catch (exception: Exception) {
                status = "Could not start reader: ${exception.localizedMessage ?: exception.javaClass.simpleName}"
                isRunning = false
                isPaused = false
            }
        } else {
            status = "Screen sharing permission was cancelled"
        }
    }
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationWarning = if (granted) "" else
            "Notifications are disabled. The reader can still run, but Android may hide its notification."
        notificationPermissionPermanentlyDenied = !granted &&
            preferences.getBoolean(PREF_NOTIFICATIONS_ASKED, false) &&
            (context as? Activity)?.shouldShowRequestPermissionRationale(POST_NOTIFICATIONS_PERMISSION) != true
        try {
            capturePermission.launch(projectionManager.createScreenCaptureIntent())
        } catch (exception: Exception) {
            status = "Could not request screen sharing: ${exception.localizedMessage ?: exception.javaClass.simpleName}"
        }
    }
    val launchCapturePermission: () -> Unit = {
        try {
            capturePermission.launch(projectionManager.createScreenCaptureIntent())
        } catch (exception: Exception) {
            status = "Could not request screen sharing: ${exception.localizedMessage ?: exception.javaClass.simpleName}"
        }
    }
    val openNotificationSettings: () -> Unit = {
        showNotificationSettings = false
        try {
            val settingsIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            } else {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(Uri.fromParts("package", context.packageName, null))
            }
            context.startActivity(settingsIntent)
        } catch (exception: Exception) {
            status = "Could not open notification settings: ${exception.localizedMessage ?: exception.javaClass.simpleName}"
        }
    }

    Scaffold { insets ->
        Box(
            modifier = Modifier.fillMaxSize().padding(insets),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 22.dp, vertical = 26.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
            Text(
                text = "EXODUS",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Manhwa Reader",
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Listen while you read in your manga app. Screen text is processed on this device.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                )
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Reader status", style = MaterialTheme.typography.titleMedium)
                    Text(status, style = MaterialTheme.typography.bodyLarge)
                    if (recognizedText.isNotBlank()) {
                        Text(
                            "Latest recognized text",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            recognizedText,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 8,
                        )
                    }
                    Text(
                        "Choose Entire screen in Android’s sharing prompt, then open Chrome or your manga app. Keep the screen awake while reading.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (notificationWarning.isNotBlank()) {
                        Text(
                            notificationWarning,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                        if (notificationPermissionPermanentlyDenied) {
                            OutlinedButton(onClick = openNotificationSettings) {
                                Text("Open notification settings")
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    modifier = Modifier.weight(1f),
                    enabled = !isRunning,
                    onClick = {
                        status = "Waiting for screen sharing permission…"
                        val permission = POST_NOTIFICATIONS_PERMISSION
                        val activity = context as? Activity
                        val notificationsGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
                        if (notificationsGranted) {
                            launchCapturePermission()
                        } else {
                            val wasAskedBefore = preferences.getBoolean(PREF_NOTIFICATIONS_ASKED, false)
                            when {
                                activity?.shouldShowRequestPermissionRationale(permission) == true ->
                                    showNotificationRationale = true
                                wasAskedBefore -> showNotificationSettings = true
                                else -> {
                                    preferences.edit { putBoolean(PREF_NOTIFICATIONS_ASKED, true) }
                                    notificationPermission.launch(permission)
                                }
                            }
                        }
                    }
                ) { Text("Start") }
                OutlinedButton(
                    modifier = Modifier.weight(1f),
                    enabled = isRunning && !isPaused,
                    onClick = {
                        context.startService(
                            Intent(context, ReaderService::class.java).setAction(ReaderService.ACTION_PAUSE)
                        )
                        isPaused = true
                        status = "Paused"
                    }
                ) { Text("Pause") }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = isRunning,
                    onClick = {
                        context.startService(
                            Intent(context, ReaderService::class.java).setAction(ReaderService.ACTION_REPLAY)
                        )
                    }
                ) { Text("Replay last detected text") }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    modifier = Modifier.weight(1f),
                    enabled = isRunning && isPaused,
                    onClick = {
                        context.startService(
                            Intent(context, ReaderService::class.java).setAction(ReaderService.ACTION_RESUME)
                        )
                        isPaused = false
                        status = "Reading"
                    }
                ) { Text("Resume") }
                OutlinedButton(
                    modifier = Modifier.weight(1f),
                    enabled = isRunning,
                    onClick = {
                        context.startService(
                            Intent(context, ReaderService::class.java).setAction(ReaderService.ACTION_STOP)
                        )
                        isRunning = false
                        isPaused = false
                        status = "Stopped"
                    }
                ) { Text("Stop") }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Voice settings", style = MaterialTheme.typography.titleMedium)
                    Text("Reading speed · ${"%.2f".format(Locale.getDefault(), readingSpeed)}×")
                    Slider(
                        value = readingSpeed,
                        onValueChange = {
                            readingSpeed = it
                            preferences.edit { putFloat(ReaderService.PREF_SPEED, it) }
                            if (isRunning) {
                                context.startService(
                                    Intent(context, ReaderService::class.java)
                                        .setAction(ReaderService.ACTION_SETTINGS)
                                        .putExtra(ReaderService.EXTRA_SPEED, it)
                                        .putExtra(ReaderService.EXTRA_VOICE, selectedVoice)
                                        .putExtra(ReaderService.EXTRA_LANGUAGE, sourceLanguage.name)
                                        .putExtra(ReaderService.EXTRA_TRANSLATION, translationEnabled)
                                )
                            }
                        },
                        valueRange = 0.65f..1.5f
                    )
                    VoicePicker(
                        voices = voices,
                        selectedVoice = selectedVoice,
                        onOpen = { shouldLoadVoices = true },
                        onVoiceSelected = {
                            selectedVoice = it
                            preferences.edit { putString(ReaderService.PREF_VOICE, it) }
                            if (isRunning) {
                                context.startService(
                                    Intent(context, ReaderService::class.java)
                                        .setAction(ReaderService.ACTION_SETTINGS)
                                        .putExtra(ReaderService.EXTRA_SPEED, readingSpeed)
                                        .putExtra(ReaderService.EXTRA_VOICE, it)
                                        .putExtra(ReaderService.EXTRA_LANGUAGE, sourceLanguage.name)
                                        .putExtra(ReaderService.EXTRA_TRANSLATION, translationEnabled)
                                )
                            }
                        }
                    )
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Reading options", style = MaterialTheme.typography.titleMedium)
                    LanguagePicker(sourceLanguage) { language ->
                        sourceLanguage = language
                        preferences.edit { putString(ReaderService.PREF_LANGUAGE, language.name) }
                        if (isRunning) context.startService(
                            Intent(context, ReaderService::class.java).setAction(ReaderService.ACTION_SETTINGS)
                                .putExtra(ReaderService.EXTRA_SPEED, readingSpeed)
                                .putExtra(ReaderService.EXTRA_VOICE, selectedVoice)
                                .putExtra(ReaderService.EXTRA_LANGUAGE, language.name)
                                .putExtra(ReaderService.EXTRA_TRANSLATION, translationEnabled)
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(
                            checked = translationEnabled,
                            onCheckedChange = { enabled ->
                                translationEnabled = enabled
                                preferences.edit { putBoolean(ReaderService.PREF_TRANSLATION, enabled) }
                                if (isRunning) context.startService(
                                    Intent(context, ReaderService::class.java).setAction(ReaderService.ACTION_SETTINGS)
                                        .putExtra(ReaderService.EXTRA_SPEED, readingSpeed)
                                        .putExtra(ReaderService.EXTRA_VOICE, selectedVoice)
                                        .putExtra(ReaderService.EXTRA_LANGUAGE, sourceLanguage.name)
                                        .putExtra(ReaderService.EXTRA_TRANSLATION, enabled)
                                )
                            }
                        )
                        Spacer(Modifier.padding(horizontal = 4.dp))
                        Text("Translate to natural English on device")
                    }
                    Text(
                        "Translation models download only when this option is enabled and Wi-Fi is available. First use may need internet and storage.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "English OCR is built in. Other script models are delivered by Google Play services and may need internet the first time.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Text(
                "OCR detects printed text regions; panel order and speaker identity can be uncertain. Exodus does not guess unclear dialogue.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        }
    }

    if (showNotificationRationale) {
        AlertDialog(
            onDismissRequest = { showNotificationRationale = false },
            title = { Text("Allow the reader notification?") },
            text = { Text("Android can show a persistent notification while Exodus captures and reads your screen. You can continue without allowing notifications.") },
            confirmButton = {
                Button(onClick = {
                    showNotificationRationale = false
                    notificationPermission.launch(POST_NOTIFICATIONS_PERMISSION)
                }) { Text("Continue") }
            },
            dismissButton = {
                OutlinedButton(onClick = {
                    showNotificationRationale = false
                    notificationWarning = "Notifications are disabled. The reader can still run, but Android may hide its notification."
                    launchCapturePermission()
                }) { Text("Continue without notification") }
            }
        )
    }

    if (showNotificationSettings) {
        AlertDialog(
            onDismissRequest = { showNotificationSettings = false },
            title = { Text("Notifications are turned off") },
            text = { Text("The reader can still capture and speak, but Android may hide its foreground-service notification. You can enable notifications in system settings.") },
            confirmButton = {
                Button(onClick = openNotificationSettings) { Text("Open settings") }
            },
            dismissButton = {
                OutlinedButton(onClick = {
                    showNotificationSettings = false
                    notificationWarning = "Notifications are disabled. The reader can still run, but Android may hide its notification."
                    launchCapturePermission()
                }) { Text("Continue without notification") }
            }
        )
    }
}

@Composable
private fun LanguagePicker(selected: ReaderLanguage, onSelected: (ReaderLanguage) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Text("Comic language", style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(4.dp))
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            Text(selected.label)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            ReaderLanguage.entries.forEach { language ->
                DropdownMenuItem(text = { Text(language.label) }, onClick = {
                    onSelected(language)
                    expanded = false
                })
            }
        }
    }
}

@Composable
private fun VoicePicker(
    voices: List<Voice>,
    selectedVoice: String,
    onOpen: () -> Unit,
    onVoiceSelected: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val selected = voices.firstOrNull { it.name == selectedVoice }
    Column {
        Text("Voice", style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(4.dp))
        OutlinedButton(onClick = { expanded = true; onOpen() }, modifier = Modifier.fillMaxWidth()) {
            Text(selected?.let { "${it.locale.getDisplayName(it.locale)} · ${it.name}" } ?: "System default")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text("System default") },
                onClick = {
                    onVoiceSelected("")
                    expanded = false
                }
            )
            voices.forEach { voice ->
                DropdownMenuItem(
                    text = { Text("${voice.locale.getDisplayName(voice.locale)} · ${voice.name}") },
                    onClick = {
                        onVoiceSelected(voice.name)
                        expanded = false
                    }
                )
            }
        }
    }
}
