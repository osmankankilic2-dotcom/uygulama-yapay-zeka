package com.aslan.assistant.service

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

internal fun termuxOutput(exit: Int?, err: Int?, message: String?, stdout: String?, stderr: String?): Pair<Int, String> {
    // Termux uses Activity.RESULT_OK (-1) for the bridge, separately from the shell exit code.
    val status = when (err) {
        null, android.app.Activity.RESULT_OK -> exit ?: -1
        android.app.Activity.RESULT_CANCELED -> 125
        else -> err
    }
    val output = listOfNotNull(stdout, stderr, message).filter { it.isNotBlank() }.joinToString("\n")
    return status to output.take(32000).ifBlank {
        if (status == 0) "Çıktı yok." else "Termux geçerli bir sonuç iletmedi."
    }
}

class TermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.data?.lastPathSegment ?: return
        val waiter = pending.remove(id) ?: return
        val data = intent.getBundleExtra("result")
        fun code(key: String): Int? = if (data?.containsKey(key) == true) data.getInt(key, -1) else null
        waiter.complete(termuxOutput(code("exitCode"), code("err"), data?.getString("errmsg"),
            data?.getString("stdout"), data?.getString("stderr")))
    }

    companion object {
        private val pending = ConcurrentHashMap<String, CompletableDeferred<Pair<Int, String>>>()
        suspend fun run(context: Context, intent: Intent): Pair<Int, String> {
            val id = UUID.randomUUID().toString()
            val callback = Intent(context, TermuxResultReceiver::class.java)
                .setData(Uri.parse("aslan-termux://result/$id"))
            val flags = PendingIntent.FLAG_ONE_SHOT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val token = PendingIntent.getBroadcast(context, 0, callback, flags)
            val waiter = CompletableDeferred<Pair<Int, String>>()
            pending[id] = waiter
            try {
                intent.putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", token)
                checkNotNull(context.startForegroundService(intent)) { "Termux servisi bulunamadı." }
                return withTimeoutOrNull(90000L) { waiter.await() }
                    ?: (-1 to "Termux 90 saniyede sonuç bildirmedi. Komut hâlâ çalışıyor olabilir. Tekrarlamadan önce Termux’u kontrol edin.")
            } finally {
                pending.remove(id)
                token.cancel()
            }
        }
    }
}
