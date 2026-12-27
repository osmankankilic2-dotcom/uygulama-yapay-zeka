package com.aslan.assistant.service

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.provider.OpenableColumns
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.trigger.ChargeClip
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object ChargeAudio {
    private var player: MediaPlayer? = null
    private fun directory(context: Context) = File(context.noBackupFilesDir, "charge").apply { mkdirs() }
    private fun resolve(context: Context, clip: ChargeClip): File? =
        clip.file.takeIf { it.matches(Regex("audio[0-9]+[.]clip")) }?.let { File(directory(context), it) }

    suspend fun importClip(context: Context, uri: Uri, connected: Boolean, low: Boolean? = null) {
        val dest = File.createTempFile("audio", ".clip", directory(context))
        var saved = false
        try {
            val clip = withContext(Dispatchers.IO) {
                val cr = context.contentResolver
                val name = runCatching {
                    cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    }
                }.getOrNull()?.take(90) ?: "Ses kaydı"
                requireNotNull(cr.openInputStream(uri)).use { input ->
                    dest.outputStream().use { out ->
                        val buffer = ByteArray(32768)
                        var size = 0
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            size += n
                            require(size <= 20 * 1024 * 1024) { "En fazla 20 MB ses dosyası seçin." }
                            out.write(buffer, 0, n)
                        }
                    }
                }
                val reader = MediaMetadataRetriever()
                try {
                    reader.setDataSource(dest.absolutePath)
                    require(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes")
                } finally { reader.release() }
                ChargeClip(dest.name, name)
            }
            replace(context, connected, clip, low)
            saved = true
        } finally { if (!saved) dest.delete() }
    }

    fun replace(context: Context, connected: Boolean, clip: ChargeClip = ChargeClip(), low: Boolean? = null) {
        stop()
        val old = SettingsStore.triggerSettings.value
        if (low != null) {
            BatteryAlerts.update(low) { it.copy(clip=clip) }
            resolve(context,if(low) old.lowAlert.clip else old.highAlert.clip)?.delete()
            return
        }
        SettingsStore.updateTriggerSettings {
            if (connected) it.copy(plugClip = clip) else it.copy(unplugClip = clip)
        }
        resolve(context, if (connected) old.plugClip else old.unplugClip)?.delete()
    }

    fun stop() {
        val previous = player
        player = null
        previous?.release()
    }

    fun play(context: Context, clip: ChargeClip, fallback: () -> Unit) {
        stop()
        val file = resolve(context, clip)
        if (file == null || !file.isFile) { fallback(); return }
        runCatching {
            val audio = MediaPlayer()
            player = audio
            audio.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            audio.setOnCompletionListener { if (player === it) stop() }
            audio.setOnErrorListener { mp, _, _ ->
                if (player === mp) { stop(); fallback() }
                true
            }
            audio.setOnPreparedListener { prepared ->
                if (player === prepared) runCatching { prepared.start() }.onFailure { stop(); fallback() }
            }
            audio.setDataSource(file.absolutePath)
            audio.prepareAsync()
        }.onFailure { stop(); fallback() }
    }
}
