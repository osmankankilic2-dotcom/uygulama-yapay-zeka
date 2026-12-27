package com.aslan.assistant.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.service.GoogleReadAccess
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.AuthorizationResult

@Composable
fun GoogleConnection() {
    val context = LocalContext.current
    val config by SettingsStore.googleToolsSettings.collectAsStateWithLifecycle()
    var scopes by remember { mutableStateOf(GoogleReadAccess.scopes()) }
    var busy by rememberSaveable { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    val wanted = listOfNotNull(GoogleReadAccess.GMAIL.takeIf { config.gmailEnabled },
        GoogleReadAccess.YOUTUBE.takeIf { config.youtubeEnabled })
    fun finish(result: AuthorizationResult?) {
        busy = false
        note = if (result != null && GoogleReadAccess.accept(result, wanted)) "Google izinleri kaydedildi."
            else "Bağlanılamadı. Google Play Hizmetlerini, hesap iznini ve uygulamanın OAuth kaydını kontrol edin."
        scopes = GoogleReadAccess.scopes()
    }
    val client = remember(context) { Identity.getAuthorizationClient(context) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        finish(runCatching { client.getAuthorizationResultFromIntent(it.data) }.getOrNull())
    }
    HorizontalDivider()
    Text("Google hesabı", style = MaterialTheme.typography.titleMedium)
    Text("Yalnızca okuma izni istenir. Hesap ve izin seçimi Google ekranında yapılır. Seçimleri değiştirdikten sonra yeniden bağlanın.")
    SettingSwitchRow("Gmail • son iletiler", config.gmailEnabled) { v ->
        if (!busy) SettingsStore.updateGoogleToolsSettings { it.copy(gmailEnabled = v) }
    }
    SettingSwitchRow("YouTube • kanal bilgileri", config.youtubeEnabled) { v ->
        if (!busy) SettingsStore.updateGoogleToolsSettings { it.copy(youtubeEnabled = v) }
    }
    OutlinedButton(enabled = !busy && wanted.isNotEmpty(), onClick = {
        busy = true
        client.authorize(GoogleReadAccess.request(wanted)).addOnSuccessListener { result ->
            if (!result.hasResolution()) finish(result)
            else runCatching { launcher.launch(IntentSenderRequest.Builder(requireNotNull(result.pendingIntent)).build()) }
                .onFailure { finish(null) }
        }.addOnFailureListener { finish(null) }
    }) { Text(if (busy) "Google bekleniyor…" else "Google ile bağlan") }
    if (scopes.isNotEmpty()) {
        Text("Yetki verilenler • " + scopes.joinToString(", ") { if (it == GoogleReadAccess.GMAIL) "Gmail" else "YouTube" })
        TextButton(enabled = !busy, onClick = {
            GoogleReadAccess.disconnect()
            scopes = emptyList()
            note = "Cihazdaki bağlantı kaldırıldı. Google iznini hesabınızın bağlantılar bölümünden iptal edebilirsiniz."
        }) { Text("Cihazdaki bağlantıyı kaldır") }
    }
    if (note.isNotBlank()) Text(note)
}
