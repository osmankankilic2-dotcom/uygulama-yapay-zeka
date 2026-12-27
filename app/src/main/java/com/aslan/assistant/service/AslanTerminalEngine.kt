package com.aslan.assistant.service

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.llm.SharedHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

@Serializable
enum class TerminalExecutionTarget(val displayLabel: String) {
    EMBEDDED_SHELL("Yerleşik Kabuk"),
    UBUNTU("Ubuntu • Yerleşik"),
    TERMUX("Termux"),
    TERMUX_UBUNTU("Ubuntu • Termux")
}

data class TerminalEntry(
    val id: Long,
    val command: String,
    val output: String,
    val exitCode: Int,
    val target: TerminalExecutionTarget,
    val durationMs: Long,
    val timestampMs: Long = System.currentTimeMillis()
)

data class TerminalEnvironmentStatus(
    val embeddedShellReady: Boolean = true,
    val workspacePath: String = "",
    val termuxInstalled: Boolean = false,
    val termuxRunPermissionGranted: Boolean = false,
    val openCodeLocalOnline: Boolean = false,
    val openCodeUrl: String = "http://127.0.0.1:4096",
    val openClawLocalOnline: Boolean = false,
    val openClawUrl: String = "http://127.0.0.1:18789",
    val lastProbeNote: String = "Yerleşik Android/Linux kabuğu hazır."
)

@Serializable
data class TerminalSettings(
    val terminalEnabled: Boolean = true,
    val selectedTarget: TerminalExecutionTarget = TerminalExecutionTarget.EMBEDDED_SHELL,
    val openCodeAgentEnabled: Boolean = true,
    val openCodeServerUrl: String = "http://127.0.0.1:4096",
    val openClawGatewayUrl: String = "http://127.0.0.1:18789",
    val preferTermuxWhenAvailable: Boolean = false,
    val preferUbuntuProotInTermux: Boolean = true,
    val allowAgentTerminalExecution: Boolean = true
)

internal fun commandPurpose(command: String): String {
    val cmd = command.trim()
    if (cmd.startsWith("dpkg-query -W")) return "Kurulu paketleri ve sürümlerini listeler."
    if (cmd.any { it in "|;&><\n" }) return "Birden çok işlem veya yönlendirme içeren kabuk komutu."
    return when (cmd.substringBefore(' ')) {
        "packages" -> "Yerleşik araçları ve çalıştırılabilir komutları listeler."
        "ls" -> "Dosya ve klasörleri listeler."
        "pwd" -> "Çalışılan klasörün yolunu gösterir."
        "cd" -> "Çalışma klasörünü değiştirir."
        "cat" -> "Dosya içeriğini gösterir."
        "date" -> "Sistem tarihini ve saatini işler."
        "df" -> "Depolama alanı kullanımını gösterir."
        "du" -> "Dosya veya klasör boyutunu hesaplar."
        "free" -> "Bellek kullanımını gösterir."
        "uname", "sysinfo" -> "Sistem bilgilerini gösterir."
        "opencode" -> when (cmd.substringAfter(' ', "").substringBefore(' ')) {
            "models" -> "OpenCode modellerini listeler."
            "run" -> "İsteği OpenCode ajanına gönderir."
            "--version" -> "OpenCode sürümünü gösterir."
            else -> "OpenCode aracını çalıştırır."
        }
        "rm" -> "Belirtilen dosya veya klasörleri siler."
        "apt", "pkg", "npm", "pip" -> "Paket yöneticisini çalıştırır."
        "echo" -> "Girilen metni ekrana yazar."
        "curl", "fetch", "download" -> "Belirtilen adrese ağ isteği gönderir."
        else -> "Çalıştırılacak program veya kabuk ifadesi • " + cmd.substringBefore(' ').take(45)
    }
}

data class TerminalRunResult(
    val success: Boolean,
    val exitCode: Int,
    val output: String,
    val target: TerminalExecutionTarget,
    val durationMs: Long
) {
    fun report(command: String): String {
        val status = if (exitCode == -1) "sonuç belirsiz" else "çıkış $exitCode"
        val display = if (output.length > 4000) output.take(4000) + "\nDevamı Terminal ekranında." else output
        return "${target.displayLabel} • $status\n${commandPurpose(command)}\nKomut: $command\n$display"
    }
}

/**
 * Dual-mode Autonomous Terminal Engine for Aslan AI Asistan:
 * 1) Built-in Zero-Setup Shell: Runs `/system/bin/sh` + Android Toybox inside a persistent app-private
 *    Linux workspace (`filesDir/aslan_home`), enhanced with native `fetch` / `download` / `sysinfo` /
 *    `pkg-setup` commands so it works on EVERY Android phone out of the box (no root, no Termux required).
 * 2) Termux & Ubuntu (proot-distro) Bridge: Sends real `com.termux.RUN_COMMAND` intents to run apt/pkg
 *    package installs, Python/Node/yt-dlp scripts, and start OpenCode (`:4096`) or OpenClaw (`:18789`).
 */
object AslanTerminalEngine {
    const val TERMUX_PACKAGE = "com.termux"
    const val TERMUX_RUN_COMMAND_PERMISSION = "com.termux.permission.RUN_COMMAND"
    private const val TERMUX_RUN_COMMAND_ACTION = "com.termux.RUN_COMMAND"
    private const val TERMUX_RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
    private const val MAX_OUTPUT_CHARS = 12_000
    private const val MAX_HISTORY_ENTRIES = 60

    private val entryIdGen = AtomicLong(1L)

    @Volatile
    private var homeDir: File? = null

    @Volatile
    private var currentDir: File? = null

    private val _entries = MutableStateFlow<List<TerminalEntry>>(emptyList())
    val entries: StateFlow<List<TerminalEntry>> = _entries.asStateFlow()

    private val _envStatus = MutableStateFlow(TerminalEnvironmentStatus())
    val envStatus: StateFlow<TerminalEnvironmentStatus> = _envStatus.asStateFlow()

    private val _currentPath = MutableStateFlow("~/workspace")
    val currentPath: StateFlow<String> = _currentPath.asStateFlow()

    fun init(context: Context) {
        val appCtx = context.applicationContext
        val home = File(appCtx.filesDir, "aslan_home").apply { mkdirs() }
        val workspace = File(home, "workspace").apply { mkdirs() }
        File(home, "bin").mkdirs()
        File(home, "scripts").mkdirs()
        File(home, "tmp").mkdirs()
        homeDir = home
        currentDir = workspace
        _currentPath.value = workspace.absolutePath
        refreshStaticStatus(appCtx)
    }

    fun refreshStaticStatus(context: Context): TerminalEnvironmentStatus {
        val termuxInstalled = isPackageInstalled(context, TERMUX_PACKAGE)
        val termuxPerm = ContextCompat.checkSelfPermission(
            context,
            TERMUX_RUN_COMMAND_PERMISSION
        ) == PackageManager.PERMISSION_GRANTED
        val prev = _envStatus.value
        val updated = prev.copy(
            embeddedShellReady = true,
            workspacePath = (homeDir ?: File(context.filesDir, "aslan_home")).absolutePath,
            termuxInstalled = termuxInstalled,
            termuxRunPermissionGranted = termuxPerm
        )
        _envStatus.value = updated
        return updated
    }

    suspend fun probeLocalAgents(
        context: Context,
        openCodeUrl: String = "http://127.0.0.1:4096",
        openClawUrl: String = "http://127.0.0.1:18789"
    ): TerminalEnvironmentStatus = coroutineScope {
        refreshStaticStatus(context)
        val ocNorm = openCodeUrl.trim().trimEnd('/')
        val clawNorm = openClawUrl.trim().trimEnd('/')

        val ocCheck = async(Dispatchers.IO) {
            isLocalHttpReachable("$ocNorm/global/health") ||
                isLocalHttpReachable("$ocNorm/config/providers") ||
                isLocalHttpReachable("$ocNorm/doc")
        }
        val clawCheck = async(Dispatchers.IO) {
            isLocalHttpReachable("$clawNorm/v1/models") ||
                isLocalHttpReachable("$clawNorm/health")
        }

        val ocUp = ocCheck.await()
        val clawUp = clawCheck.await()
        val base = _envStatus.value
        val note = buildString {
            append("Yerleşik Kabuk: Hazır")
            if (base.termuxInstalled) {
                append(if (base.termuxRunPermissionGranted) " • Termux: İzinli" else " • Termux: Kurulu (izin gerekli)")
            }
            if (ocUp) append(" • OpenCode (:4096): ÇEVRİMİÇİ")
            if (clawUp) append(" • OpenClaw (:18789): ÇEVRİMİÇİ")
        }
        val next = base.copy(
            openCodeLocalOnline = ocUp,
            openCodeUrl = ocNorm,
            openClawLocalOnline = clawUp,
            openClawUrl = clawNorm,
            lastProbeNote = note
        )
        _envStatus.value = next
        next
    }

    fun clearHistory() {
        _entries.value = emptyList()
    }

    /**
     * Checks whether a shell command is potentially destructive (needs explicit user confirmation
     * when Full Authority Mode is off, or hard-blocked when trying to wipe device partitions).
     */
    fun isHardBlockedCommand(command: String): Boolean {
        val norm = command.trim().lowercase().replace(Regex("""\s+"""), " ")
        return norm.contains("rm -rf /") ||
            norm.contains("rm -rf /*") ||
            norm.contains("mkfs") ||
            norm.contains("dd if=") && norm.contains("/dev/block") ||
            norm.contains(":(){ :|:& };:")
    }

    fun isHighImpactCommand(command: String): Boolean {
        val norm = command.trim().lowercase()
        return norm.startsWith("rm ") ||
            norm.contains(" rm ") ||
            norm.contains("apt install") ||
            norm.contains("pkg install") ||
            norm.contains("npm install") ||
            norm.contains("pip install") ||
            norm.contains("curl ") && norm.contains("| sh") ||
            norm.contains("curl ") && norm.contains("| bash")
    }

    suspend fun runCommand(
        context: Context,
        rawCommand: String,
        target: TerminalExecutionTarget = TerminalExecutionTarget.EMBEDDED_SHELL,
        timeoutSec: Int = 25
    ): TerminalRunResult {
        if (!com.aslan.assistant.data.SettingsStore.terminalSettings.value.terminalEnabled) {
            return TerminalRunResult(false, 126, "Terminal ayarlardan kapatıldı.", target, 0L)
        }
        val cmd = rawCommand.trim()
        if (cmd.isBlank()) {
            return TerminalRunResult(false, 1, "Boş komut çalıştırılamaz.", target, 0L)
        }
        if (isHardBlockedCommand(cmd)) {
            val msg = "Güvenlik engeli: Bu yıkıcı komut cihaz koruması nedeniyle engellendi."
            recordEntry(cmd, msg, 126, target, 0L)
            return TerminalRunResult(false, 126, msg, target, 0L)
        }

        if (homeDir == null) init(context)
        val startMs = System.currentTimeMillis()

        // Handle built-in helper commands directly inside Aslan (fast, zero-dependency, works without curl!)
        if (target == TerminalExecutionTarget.EMBEDDED_SHELL) {
            val builtin = tryHandleBuiltInCommand(context, cmd)
            if (builtin != null) {
                val dur = System.currentTimeMillis() - startMs
                if (cmd != "clear") {
                    recordEntry(cmd, builtin.second, if (builtin.first) 0 else 1, target, dur)
                }
                return TerminalRunResult(builtin.first, if (builtin.first) 0 else 1, builtin.second, target, dur)
            }
        }

        val result = when (target) {
            TerminalExecutionTarget.EMBEDDED_SHELL -> executeEmbeddedShell(cmd, timeoutSec)
            TerminalExecutionTarget.UBUNTU -> {
                val listing = cmd == "opencode models --standalone" || cmd == "opencode models"
                if (listing && com.aslan.assistant.data.SettingsStore.terminalSettings.value.openCodeAgentEnabled) {
                    try {
                        val type = com.aslan.assistant.llm.ProviderType.OPENCODE_UBUNTU
                        val models = com.aslan.assistant.llm.LlmProviderFactory.createForType(type).fetchModels()
                        com.aslan.assistant.data.SettingsStore.cacheModelsForProvider(type,models)
                        TerminalRunResult(true,0,models.joinToString("\n") { it.id },target,System.currentTimeMillis()-startMs)
                    } catch(e: kotlinx.coroutines.CancellationException) { throw e }
                    catch(e: Exception) {
                        TerminalRunResult(false,1,e.message ?: "Ubuntu model listesi alınamadı.",target,System.currentTimeMillis()-startMs)
                    }
                } else executeEmbeddedShell(cmd, maxOf(timeoutSec, 90), context)
            }
            TerminalExecutionTarget.TERMUX -> dispatchToTermux(context, cmd, insideUbuntu = false)
            TerminalExecutionTarget.TERMUX_UBUNTU -> dispatchToTermux(context, cmd, insideUbuntu = true)
        }

        recordEntry(cmd, result.output, result.exitCode, result.target, result.durationMs)
        AppLogger.info("Terminal", "[${result.target.name}] exit=${result.exitCode} (${result.durationMs} ms)")
        return result
    }

    private suspend fun tryHandleBuiltInCommand(context: Context, cmd: String): Pair<Boolean, String>? {
        val lower = cmd.lowercase()
        if (lower == "free-ai" || lower.startsWith("free-ai ")) return OpenCodeTerminal.askFree(cmd.substringAfter(' ', ""))
        if (lower == "opencode" || lower.startsWith("opencode ")) return OpenCodeTerminal.execute(cmd)
        if (lower == "clear" || lower == "cls") {
            clearHistory()
            return true to ""
        }
        if (lower == "packages") return withContext(Dispatchers.IO) {
            val commands = listOfNotNull(File("/system/bin"), homeDir?.let { File(it, "bin") })
                .flatMap { it.listFiles().orEmpty().asList() }
                .filter { it.isFile && it.canExecute() }.map { it.name }.distinct().sorted()
            true to buildString {
                appendLine("Yerleşik Android kabuğunda apt veya dpkg paket veritabanı yok.")
                appendLine("Aslan araçları • packages, help, sysinfo, fetch, download, free-ai, opencode")
                appendLine("Ubuntu • " + if (UbuntuTerminal.installed(context)) "Kurulu" else "Kurulu değil")
                appendLine("Çalıştırılabilir komutlar (${commands.size})")
                append(commands.joinToString(", ").ifEmpty { "Android klasör listesini paylaşmadı." })
            }
        }
        if (lower == "help" || lower == "yardim") {
            return true to buildString {
                appendLine("Aslan Yerleşik Terminal Komutları:")
                appendLine("• ls, pwd, cd <klasor>, cat, grep, sed, awk, find, tar, gzip, base64, ping, df, ps")
                appendLine("• packages           -> Kullanılabilir kabuk araçlarını listeler")
                appendLine("• sysinfo            -> Cihaz, Android sürümü, mimari ve depolama özeti")
                appendLine("• fetch <url>        -> HTTPS sayfayı / API'yi doğrudan indirip metin döndürür (curl gerekmez)")
                appendLine("• download <url> <ad>-> Dosyayı çalışma alanına kaydeder")
                appendLine("• ubuntu-setup       -> Termux + Ubuntu (proot-distro) tek komut kurulum scripti")
                appendLine(OpenCodeTerminal.help)
                appendLine("• opencode-setup     -> Termux için OpenCode kurulum ve başlatma komutları")
                appendLine("• openclaw-setup     -> OpenClaw yerel otonom ajan kurulum scripti")
                appendLine("• clear              -> Ekranı temizler")
            }.trim()
        }
        if (lower == "sysinfo") {
            val home = homeDir ?: context.filesDir
            val freeMb = home.usableSpace / (1024L * 1024L)
            val totalMb = home.totalSpace / (1024L * 1024L)
            val status = refreshStaticStatus(context)
            return true to buildString {
                appendLine("Cihaz: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})")
                appendLine("Mimari (ABI): ${Build.SUPPORTED_ABIS.joinToString(", ")}")
                appendLine("Çalışma Alanı: ${currentDir?.absolutePath ?: home.absolutePath}")
                appendLine("Boş Depolama: $freeMb MB / $totalMb MB")
                appendLine("Termux: ${if (status.termuxInstalled) "Kurulu" else "Kurulu değil"} | İzin: ${if (status.termuxRunPermissionGranted) "Açık" else "Kapalı"}")
                appendLine("OpenCode (:4096): ${if (status.openCodeLocalOnline) "Çevrimiçi" else "Bağlı değil"} | OpenClaw (:18789): ${if (status.openClawLocalOnline) "Çevrimiçi" else "Bağlı değil"}")
            }.trim()
        }
        if (lower == "ubuntu-setup") {
            return true to UBUNTU_PROOT_SETUP_SCRIPT
        }
        if (lower == "opencode-setup") {
            return true to OPENCODE_INSTALL + "\n" + OPENCODE_START
        }
        if (lower == "openclaw-setup") {
            return true to OPENCLAW_TERMUX_SETUP_SCRIPT
        }
        if (lower == "pwd") {
            return true to (currentDir?.absolutePath ?: homeDir?.absolutePath.orEmpty())
        }
        if (cmd.startsWith("cd ") && cmd.none { it in "|&;<>\n" }) {
            val targetArg = cmd.removePrefix("cd ").trim()
            val home = homeDir ?: context.filesDir
            val nextDir = when {
                targetArg.isBlank() || targetArg == "~" -> File(home, "workspace")
                targetArg == ".." -> (currentDir?.parentFile ?: home)
                targetArg.startsWith("/") -> File(targetArg)
                else -> File(currentDir ?: home, targetArg)
            }.canonicalFile
            // Keep navigation safely inside app sandbox or readable dirs
            return if (nextDir.exists() && nextDir.isDirectory) {
                currentDir = nextDir
                _currentPath.value = nextDir.absolutePath
                true to "Dizin değiştirildi: ${nextDir.absolutePath}"
            } else {
                false to "Dizin bulunamadı: $targetArg"
            }
        }
        if (lower.startsWith("fetch ")) {
            val url = cmd.substringAfter(' ').trim()
            return fetchUrlAsText(url)
        }
        if (lower.startsWith("download ")) {
            val parts = cmd.split(Regex("""\s+"""), limit = 3)
            val url = parts.getOrNull(1).orEmpty()
            val fileName = parts.getOrNull(2)?.ifBlank { null }
                ?: url.substringAfterLast('/').substringBefore('?').ifBlank { "downloaded_file.txt" }
            return downloadUrlToWorkspace(url, fileName)
        }
        return null
    }

    private suspend fun fetchUrlAsText(url: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!url.startsWith("https://") && !url.startsWith("http://127.0.0.1") && !url.startsWith("http://localhost")) {
            return@withContext false to "Güvenlik nedeniyle yalnızca https:// veya yerel 127.0.0.1 adresleri çekilebilir."
        }
        runCatching {
            val req = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", "AslanTerminal/8.0")
                .build()
            SharedHttpClient.withTimeout(20).newCall(req).execute().use { resp ->
                val body = resp.body.string()
                if (!resp.isSuccessful) {
                    false to "HTTP ${resp.code}: ${body.take(400)}"
                } else {
                    true to body.take(MAX_OUTPUT_CHARS)
                }
            }
        }.getOrElse { err ->
            false to "İndirme hatası: ${err.message}"
        }
    }

    private suspend fun downloadUrlToWorkspace(url: String, fileName: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!url.startsWith("https://") && !url.startsWith("http://127.0.0.1")) {
            return@withContext false to "Yalnızca https:// veya yerel 127.0.0.1 adreslerinden indirme desteklenir."
        }
        val safeName = fileName.replace(Regex("""[^a-zA-Z0-9._-]"""), "_").take(80)
        val outFile = File(currentDir ?: homeDir ?: return@withContext false to "Çalışma dizini hazır değil.", safeName)
        runCatching {
            val req = Request.Builder().url(url).get().header("User-Agent", "AslanTerminal/8.0").build()
            SharedHttpClient.withTimeout(30).newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext false to "HTTP ${resp.code}"
                val bytes = resp.body.bytes()
                outFile.writeBytes(bytes)
                true to "İndirildi: ${outFile.name} (${bytes.size} bayt)"
            }
        }.getOrElse { err ->
            false to "Dosya indirilemedi: ${err.message}"
        }
    }

    private suspend fun executeEmbeddedShell(command: String, timeoutSec: Int, ubuntu: Context? = null): TerminalRunResult = withContext(Dispatchers.IO) {
        val shellTarget = if (ubuntu == null) TerminalExecutionTarget.EMBEDDED_SHELL else TerminalExecutionTarget.UBUNTU
        val start = System.currentTimeMillis()
        val home = homeDir ?: File("/tmp")
        val work = currentDir ?: home
        try {
            val pb = if (ubuntu != null) UbuntuTerminal.process(ubuntu, command)
            else ProcessBuilder("/system/bin/sh", "-c", command)
                .directory(work).redirectErrorStream(true).apply {
                    environment().apply {
                        put("HOME", home.absolutePath)
                        put("TMPDIR", File(home, "tmp").absolutePath)
                        val existingPath = get("PATH") ?: "/system/bin:/system/xbin"
                        put("PATH", "${File(home, "bin").absolutePath}:$existingPath")
                    }
                }
            val process = pb.start()
            process.outputStream.close()
            val outBuilder = StringBuffer()
            val readerThread = Thread {
                runCatching {
                    process.inputStream.bufferedReader().use { r ->
                        val buf = CharArray(2048)
                        var n: Int
                        while (r.read(buf).also { n = it } != -1) {
                            if (outBuilder.length < MAX_OUTPUT_CHARS) {
                                outBuilder.append(buf, 0, minOf(n, MAX_OUTPUT_CHARS - outBuilder.length))
                            }
                        }
                    }
                }
            }
            readerThread.start()

            val finished = process.waitFor(timeoutSec.coerceIn(5, 120).toLong(), TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                readerThread.join(500L)
                val elapsed = System.currentTimeMillis() - start
                return@withContext TerminalRunResult(
                    success = false,
                    exitCode = 124,
                    output = outBuilder.toString().ifBlank { "Komut $timeoutSec sn zaman aşımına uğradı." },
                    target = shellTarget,
                    durationMs = elapsed
                )
            }
            readerThread.join(1_000L)
            val exitCode = process.exitValue()
            val elapsed = System.currentTimeMillis() - start
            val text = outBuilder.toString().trim().ifBlank {
                if (exitCode == 0) "(Çıktı yok — başarıyla tamamlandı)" else "(Çıkış kodu: $exitCode)"
            }
            TerminalRunResult(
                success = exitCode == 0,
                exitCode = exitCode,
                output = text,
                target = shellTarget,
                durationMs = elapsed
            )
        } catch (err: Throwable) {
            val elapsed = System.currentTimeMillis() - start
            TerminalRunResult(
                success = false,
                exitCode = 1,
                output = "Kabuk hatası: ${err.message ?: err::class.java.simpleName}",
                target = shellTarget,
                durationMs = elapsed
            )
        }
    }

    /**
     * Dispatches a command into Termux (or Ubuntu inside Termux `proot-distro`) via the official
     * `com.termux.RUN_COMMAND` intent API.
     */
    private suspend fun dispatchToTermux(
        context: Context,
        command: String,
        insideUbuntu: Boolean
    ): TerminalRunResult {
        val start = System.currentTimeMillis()
        val target = if (insideUbuntu) TerminalExecutionTarget.TERMUX_UBUNTU else TerminalExecutionTarget.TERMUX
        val status = refreshStaticStatus(context)

        if (!status.termuxInstalled) {
            return TerminalRunResult(
                success = false,
                exitCode = 127,
                output = "Termux telefonunuzda kurulu değil. Ubuntu / apt / npm / OpenCode / OpenClaw paketleri için F-Droid veya GitHub üzerinden Termux kurabilirsiniz. Bu sırada 'Yerleşik Kabuk' modu kuruluma gerek kalmadan doğrudan çalışır.",
                target = target,
                durationMs = System.currentTimeMillis() - start
            )
        }
        if (!status.termuxRunPermissionGranted) {
            return TerminalRunResult(
                success = false,
                exitCode = 126,
                output = "Termux komut çalıştırma izni (com.termux.permission.RUN_COMMAND) henüz açık değil. Uygulama Bilgileri > İzinler > Ek İzinler > 'Termux ortamında komut çalıştır' iznini açın ve Termux içinde ~/.termux/termux.properties dosyasına 'allow-external-apps=true' ekleyin.",
                target = target,
                durationMs = System.currentTimeMillis() - start
            )
        }

        val fullShellCmd = if (insideUbuntu) {
            val escaped = command.replace("'", "'\"'\"'")
            "proot-distro login ubuntu -- bash -lc '$escaped'"
        } else {
            command
        }

        val intent = Intent(TERMUX_RUN_COMMAND_ACTION).apply {
            setClassName(TERMUX_PACKAGE, TERMUX_RUN_COMMAND_SERVICE)
            putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
            putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", fullShellCmd))
            putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home")
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
        }

        return try {
            val (exit, output) = TermuxResultReceiver.run(context, intent)
            TerminalRunResult(exit == 0, exit, output, target, System.currentTimeMillis() - start)
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (err: Exception) {
            TerminalRunResult(
                success = false,
                exitCode = 1,
                output = "Termux servisi başlatılamadı (${err.message}). Termux'u bir kez açıp ~/.termux/termux.properties dosyasında allow-external-apps=true ayarının açık olduğundan emin olun.",
                target = target,
                durationMs = System.currentTimeMillis() - start
            )
        }
    }

    fun openTermuxOrDownloadPage(context: Context): Pair<Boolean, String> {
        val launch = context.packageManager.getLaunchIntentForPackage(TERMUX_PACKAGE)
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return runCatching {
                context.startActivity(launch)
                true to "Termux açıldı."
            }.getOrElse { false to "Termux açılamadı: ${it.message}" }
        }
        val fdroidIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://f-droid.org/packages/com.termux/")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(fdroidIntent)
            true to "Termux kurulu değil; F-Droid indirme sayfası açıldı."
        }.getOrElse { false to "Tarayıcı açılamadı: ${it.message}" }
    }

    private fun isLocalHttpReachable(url: String): Boolean {
        return runCatching {
            val req = Request.Builder().url(url).get().build()
            SharedHttpClient.withTimeout(2).newCall(req).execute().use { resp ->
                resp.isSuccessful
            }
        }.getOrDefault(false)
    }

    private fun isPackageInstalled(context: Context, packageName: String): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(packageName, 0)
            }
            true
        }.getOrDefault(false)
    }

    private fun recordEntry(
        cmd: String,
        output: String,
        exitCode: Int,
        target: TerminalExecutionTarget,
        durationMs: Long
    ) {
        val entry = TerminalEntry(
            id = entryIdGen.getAndIncrement(),
            command = cmd,
            output = output,
            exitCode = exitCode,
            target = target,
            durationMs = durationMs
        )
        _entries.value = (_entries.value + entry).takeLast(MAX_HISTORY_ENTRIES)
    }

    const val UBUNTU_PROOT_SETUP_SCRIPT: String =
        "mkdir -p ~/.termux && grep -qxF 'allow-external-apps=true' ~/.termux/termux.properties 2>/dev/null || echo 'allow-external-apps=true' >> ~/.termux/termux.properties && pkg update -y && pkg install -y proot-distro curl git && proot-distro install ubuntu && proot-distro login ubuntu -- bash -lc 'apt update && apt install -y curl git python3 nodejs npm'"

    const val OPENCODE_INSTALL = "pkg update && pkg install opencode"
    const val OPENCODE_START =
        "read -r -s -p 'OpenCode sunucu parolası: ' OPENCODE_SERVER_PASSWORD && " +
        "echo && test -n \"\$OPENCODE_SERVER_PASSWORD\" && " +
        "export OPENCODE_SERVER_PASSWORD OPENCODE_PASSWORD=\"\$OPENCODE_SERVER_PASSWORD\" OPENCODE_SERVER_USERNAME=opencode && " +
        "exec opencode serve --hostname 127.0.0.1 --port 4096"

    const val OPENCLAW_TERMUX_SETUP_SCRIPT: String =
        "proot-distro login ubuntu -- bash -lc 'npm install -g openclaw@latest && openclaw gateway --port 18789'"
}
