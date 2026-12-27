package com.aslan.assistant.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.aslan.assistant.llm.*
import com.aslan.assistant.service.VideoReader
import kotlinx.coroutines.*

@Composable
fun VideoAnalysisPanel(settings: LlmSettings) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var video by remember { mutableStateOf<Uri?>(null) }
    var audio by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    var task by remember { mutableStateOf<Job?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) {
        if (it != null) { video = it; result = "Video seçildi." }
    }
    val vision = settings.forJob(ModelJob.VISION)
    HorizontalDivider()
    Text("Video inceleme", style = MaterialTheme.typography.titleMedium)
    Text("Altı örnek kare tek görsel olarak ${vision.activeProvider.shortLabel} / ${vision.modelFor(vision.activeProvider)} modeline gönderilir. Video dosyası yüklenmez.")
    SettingSwitchRow("Video sesini de parçalara bölüp OVHcloud Whisper’a gönder", audio) { if (task == null) audio = it }
    OutlinedButton(enabled = task == null, onClick = { picker.launch("video/*") }) { Text("Video seç") }
    if (video != null && task == null) {
        Button(onClick = {
            val uri = video ?: return@Button
            result = "Kareler inceleniyor…"
            task = scope.launch {
                try {
                    result = try { VideoReader.describe(context, uri, vision) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { "Kareler incelenemedi. ${e.message}" }
                    if (audio) {
                        result += "\nSes işleniyor…"
                        VideoReader.transcribe(context, uri, settings.ovhWhisperModel) { part ->
                            scope.launch { result += part }
                        }
                    }
                } catch (e: CancellationException) { result += "\nİptal edildi." }
                catch (e: Exception) { result += "\nSes işlenemedi. ${e.message}" }
                finally { task = null }
            }
        }) { Text("İncelemeyi başlat") }
    }
    if (task != null) TextButton(onClick = { task?.cancel() }) { Text("İptal et") }
    if (result.isNotBlank()) Text(result)
}
