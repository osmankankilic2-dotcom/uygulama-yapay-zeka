package com.aslan.assistant.trigger

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aslan.assistant.agent.AgentLoopController
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.AssistantRunState
import com.aslan.assistant.data.ServiceStateHolder
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.speech.OfflineLanguageChecker
import com.aslan.assistant.speech.SpeechController
import com.aslan.assistant.ui.theme.AslanTheme
import com.aslan.assistant.util.FeedbackController

/**
 * Translucent bottom-sheet Assistant Voice Overlay Activity.
 * Launched by:
 * - Long-press Home button / Power button (Default Digital Assistant: ACTION_ASSIST / VoiceInteractionSession)
 * - Volume Up + Volume Down combo / Volume Up long press
 * - Quick Settings Tile / Notification / App Shortcut / Floating Button / Main Screen "Konuş"
 *
 * Keeps a genuine foreground Activity context so Android 14+ microphone recognition ALWAYS works,
 * listens patiently without premature cutoffs, and dismisses cleanly once the command starts executing.
 */
class AssistActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val keyguard = getSystemService(android.app.KeyguardManager::class.java)
        if (keyguard?.isDeviceLocked == true) {
            if (android.os.Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true)
            else window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
            keyguard.requestDismissKeyguard(this, object : android.app.KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissCancelled() = finish()
                override fun onDismissError() = finish()
                override fun onDismissSucceeded() {
                    if (android.os.Build.VERSION.SDK_INT >= 27) setShowWhenLocked(false)
                    else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
                    if (!isFinishing && !isDestroyed && !keyguard.isDeviceLocked) showAssistant() else finish()
                }
            })
            return
        }
        showAssistant()
    }

    private fun showAssistant() {
        val action = intent?.action.orEmpty()
        val isShortcut = action == ACTION_SHORTCUT_START
        if (isShortcut && !SettingsStore.triggerSettings.value.appShortcutEnabled) {
            AppLogger.info("Trigger", "Uygulama kısayolu ayarlarda kapalı.")
            finish()
            return
        }

        val source = intent?.getStringExtra(EXTRA_TRIGGER_SOURCE)
            ?: when (action) {
                ACTION_SHORTCUT_START -> "Uygulama kısayolu"
                Intent.ACTION_ASSIST, Intent.ACTION_VOICE_COMMAND -> "Ana Ekran / Güç Tuşu Asistanı"
                else -> "Sesli Asistan"
            }

        AppLogger.info("AssistOverlay", "Canlı sesli asistan penceresi açıldı (kaynak: $source).")

        setContent {
            AslanTheme {
                AssistVoiceBottomSheet(
                    source = source,
                    activity = this,
                    onCommandSubmitted = { command ->
                        SpeechController.stopListening()
                        // Start ForegroundService WHILE AssistActivity is still in foreground (Android 14+ safe!)
                        com.aslan.assistant.service.AssistantForegroundService.startOrUpdate(
                            context = applicationContext,
                            runState = AssistantRunState.RUNNING,
                            detail = "Komut işleniyor: $command",
                            useMicrophoneType = false
                        )
                        com.aslan.assistant.agent.ChatSessionController.submitFromAssistant(applicationContext, command)
                        finish()
                    },
                    onDismiss = {
                        SpeechController.stopListening()
                        if (ServiceStateHolder.runState.value == AssistantRunState.LISTENING) {
                            ServiceStateHolder.stopSession(applicationContext, announce = false)
                        }
                        finish()
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onDestroy() {
        if (SpeechController.isListening.value) {
            SpeechController.stopListening()
        }
        super.onDestroy()
    }

    companion object {
        const val ACTION_SHORTCUT_START = "com.aslan.assistant.action.SHORTCUT_START"
        const val ACTION_OPEN_VOICE_SHEET = "com.aslan.assistant.action.OPEN_VOICE_SHEET"
        private const val EXTRA_TRIGGER_SOURCE = "extra_trigger_source"

        fun launch(context: Context, source: String) {
            val intent = Intent(context, AssistActivity::class.java).apply {
                action = ACTION_OPEN_VOICE_SHEET
                putExtra(EXTRA_TRIGGER_SOURCE, source)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
            }
            runCatching {
                context.startActivity(intent)
            }.onFailure { err ->
                AppLogger.error("AssistOverlay", "Sesli asistan penceresi açılamadı", err)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AssistVoiceBottomSheet(
    source: String,
    activity: ComponentActivity,
    onCommandSubmitted: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val isListening by SpeechController.isListening.collectAsStateWithLifecycle()
    val partialText by SpeechController.partialText.collectAsStateWithLifecycle()
    val rmsLevel by SpeechController.rmsLevel.collectAsStateWithLifecycle()
    val remainingSilenceSec by SpeechController.remainingSilenceSec.collectAsStateWithLifecycle()
    val statusHint by SpeechController.statusHint.collectAsStateWithLifecycle()
    val needsOfflinePack by SpeechController.needsOfflinePackDownload.collectAsStateWithLifecycle()
    val speechSettings by SettingsStore.speechSettings.collectAsStateWithLifecycle()
    val livePrepNotice by com.aslan.assistant.agent.SpeculativePreExecutor.livePrepNotice.collectAsStateWithLifecycle()

    var typedText by remember { mutableStateOf("") }
    var showTextInput by remember { mutableStateOf(false) }
    var hasMic by remember { mutableStateOf(SpeechController.hasMicPermission(activity)) }

    fun beginListening(forceOnlineOnce: Boolean = false) {
        if (!SpeechController.hasMicPermission(activity)) {
            hasMic = false
            return
        }
        com.aslan.assistant.agent.SpeculativePreExecutor.resetForNewUtterance()
        SpeechController.startListening(
            hostContext = activity,
            forceOnlineOnce = forceOnlineOnce,
            postSpeechCommitMs = 900L,
            onPartialSpeech = { partial ->
                com.aslan.assistant.agent.SpeculativePreExecutor.onLivePartialSpeech(activity.applicationContext, partial)
            },
            onTranscriptReady = { transcript ->
                onCommandSubmitted(transcript)
            }
        )
    }

    val micPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMic = granted
        if (granted) {
            beginListening(forceOnlineOnce = false)
        }
    }

    LaunchedEffect(Unit) {
        if (!hasMic) {
            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            FeedbackController.playStartFeedbackAndThen(activity) {
                beginListening(forceOnlineOnce = false)
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            SpeechController.stopListening()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.25f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            ),
        contentAlignment = Alignment.BottomCenter
    ) {
        Card(
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        val timerSuffix = when {
                            !isListening -> ""
                            speechSettings.continuousLongListening -> " (Sürekli)"
                            else -> " (${remainingSilenceSec} sn)"
                        }
                        Text(
                            text = if (isListening) "Aslan Dinliyor$timerSuffix" else "Aslan AI Asistan",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics {
                                heading()
                                liveRegion = LiveRegionMode.Polite
                            }
                        )
                        Text(
                            text = "$source • ${speechSettings.sttEngineMode.displayLabel.substringBefore('(').trim()}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("Kapat") }
                }

                // Live audio volume bar while listening
                if (isListening) {
                    LinearProgressIndicator(
                        progress = { rmsLevel.coerceIn(0.08f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                    )
                }

                // Live recognized speech text or status hint
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite }
                ) {
                    Text(
                        text = partialText.ifBlank { statusHint },
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (partialText.isNotBlank()) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.padding(14.dp)
                    )
                }

                livePrepNotice?.let { prep ->
                    Text(
                        text = "⚡ $prep",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                // Missing offline pack quick resolution right inside the assistant sheet!
                if (needsOfflinePack) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { beginListening(forceOnlineOnce = true) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) { Text("Bu Sefer Çevrimiçi Dinle") }

                        OutlinedButton(
                            onClick = {
                                SettingsStore.updateSpeechSettings { it.copy(allowOnlineRecognizerFallback = true) }
                                beginListening(forceOnlineOnce = true)
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) { Text("Her Zaman Çevrimiçi İzin Ver") }

                        OutlinedButton(
                            onClick = { OfflineLanguageChecker.openOfflineSpeechPackSettings(activity) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) { Text("Çevrimdışı Paketi İndir") }
                    }
                }

                // Long/patient listening toggle & action buttons
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (isListening && partialText.isNotBlank()) {
                        Button(
                            onClick = { SpeechController.finishAndSubmitNow() },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) { Text("Hemen Gönder") }
                    } else if (!isListening) {
                        Button(
                            onClick = {
                                if (!hasMic) micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                else beginListening(forceOnlineOnce = false)
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) { Text("Tekrar Dinle") }
                    }

                    FilterChip(
                        selected = speechSettings.continuousLongListening,
                        onClick = {
                            val next = !speechSettings.continuousLongListening
                            SettingsStore.updateSpeechSettings { it.copy(continuousLongListening = next) }
                        },
                        label = { Text(if (speechSettings.continuousLongListening) "Uzun Dinleme: Açık" else "Uzun Dinleme") },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    )

                    OutlinedButton(
                        onClick = { showTextInput = !showTextInput },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text(if (showTextInput) "Klavyeyi Gizle" else "Yazarak Söyle") }
                }

                if (showTextInput) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedTextField(
                            value = typedText,
                            onValueChange = { typedText = it },
                            label = { Text("Komutunuzu yazın") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                val cmd = typedText.trim()
                                if (cmd.isNotBlank()) onCommandSubmitted(cmd)
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 52.dp)
                        ) { Text("Gönder") }
                    }
                }
            }
        }
    }
}
