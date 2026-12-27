package com.aslan.assistant.llm

import android.content.Context
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.service.UbuntuTerminal
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Private loopback only. Reuse the core within a turn, then release RAM and temporary session storage. */
internal object UbuntuCore {
    lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val mutex = Mutex()
    private var active: Instance? = null
    private var timer: Job? = null
    private class Instance(val proc: Process, val dir: File, val client: OpenCodeV2) {
        fun close() {
            runCatching { proc.outputStream.close() }
            if (!proc.waitFor(2500L, TimeUnit.MILLISECONDS)) {
                proc.destroy()
                if (!proc.waitFor(500L,TimeUnit.MILLISECONDS)) proc.destroyForcibly()
            }
            runCatching { Files.walk(dir.toPath()).use { files ->
                files.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            } }
        }
    }

    private suspend fun start(): Instance {
        val context = app
        check(UbuntuTerminal.installed(context)) { "Terminal ve OpenCode bölümünde önce Ubuntu ve OpenCode’u kurun." }
        val dir = Files.createTempDirectory(context.cacheDir.toPath(), "oc-session-").toFile()
        val token = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(24).also { SecureRandom().nextBytes(it) })
        // Credentials never occur in the command string, terminal history or argv.
        val script = """
            set -eu
            read -r OPENCODE_PASSWORD
            export OPENCODE_PASSWORD OPENCODE_SERVER_USERNAME=opencode
            export OPENCODE_SERVER_PASSWORD="${'$'}OPENCODE_PASSWORD"
            /usr/local/bin/opencode serve --hostname 127.0.0.1 --port 0 </dev/null &
            pid=${'$'}!
            trap 'kill "${'$'}pid" 2>/dev/null || true' EXIT
            read -r -t 300 unused || true
        """.trimIndent()
        val process = UbuntuTerminal.process(context,script,dir).start()
        val ready = CompletableDeferred<Int>()
        val linePattern = Regex("""server listening on http://127\.0\.0\.1:(\d+)""",RegexOption.IGNORE_CASE)
        try {
            thread(isDaemon=true, name="Aslan-OpenCode") {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            linePattern.find(line)?.groupValues?.get(1)?.toIntOrNull()?.let { ready.complete(it) }
                        }
                    }
                } catch (_: IOException) {
                } finally {
                    ready.completeExceptionally(IOException("OpenCode başlatılamadı. Ubuntu’da opencode --version komutunu deneyin."))
                }
            }
            process.outputStream.apply { write("$token\n".toByteArray()); flush() }
            val port = withTimeoutOrNull(42_000L) { ready.await() }
                ?: throw IOException("Ubuntu çalıştı ancak OpenCode sunucusu hazır olmadı.")
            val client = OpenCodeV2("http://127.0.0.1:$port",okhttp3.Credentials.basic("opencode",token))
            return Instance(process,dir,client)
        } catch (e: Throwable) {
            Instance(process,dir,OpenCodeV2("",null)).close()
            throw e
        }
    }

    fun release() {
        scope.launch { mutex.withLock { active?.close(); active = null } }
    }

    suspend fun <T> use(block: suspend (OpenCodeV2)->T): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cfg = SettingsStore.terminalSettings.value
            check(cfg.terminalEnabled && cfg.openCodeAgentEnabled) { "Terminal ve OpenCode bağlantısı kapalı." }
            check(!SettingsStore.llmSettings.value.onlyUseOwnApiKey) { "Yerleşik OpenCode için yalnızca kendi anahtarımı kullan seçeneğini kapatın." }
            timer?.cancel()
            val core = active?.takeIf { it.proc.isAlive } ?: run {
                active?.close()
                start().also { active = it }
            }
            try {
                block(core.client)
            } finally {
                timer = scope.launch {
                    delay(45_000)
                    mutex.withLock { if (core === active) { core.close(); active = null } }
                }
            }
        }
    }
}

internal class UbuntuOpenCodeProvider(private val model: String) : LlmProvider {
    override val providerName = "OpenCode Ubuntu"
    override suspend fun fetchModels() = UbuntuCore.use { client ->
        client.models() ?: throw IOException("Yerleşik OpenCode v2 kataloğu okunamadı.")
    }
    override suspend fun complete(request: LlmRequest) = UbuntuCore.use { client ->
        client.complete(model,request,providerName) ?: throw IOException("Yerleşik OpenCode v2 erişilemedi.")
    }
    override suspend fun testConnection(): EndpointTestResult {
        val start = System.currentTimeMillis()
        return try {
            val list = fetchModels()
            EndpointTestResult(true,"OpenCode hazır",System.currentTimeMillis()-start,"${list.size} etkin model. Kota sınanmadı.")
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { EndpointTestResult(false,"Bağlantı kurulamadı",System.currentTimeMillis()-start,e.message.orEmpty()) }
    }
}
