package com.aslan.assistant.service

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import java.io.File
import java.nio.file.Files

internal object UbuntuTerminal {
    private fun root(context: Context) = File(context.noBackupFilesDir, "ubuntu-24.04.4-oc2.6.7")
    fun installed(context: Context) = listOf("usr/local/bin/opencode", "bin/bash", "usr/bin/env").all {
        File(root(context), it).let { f -> f.isFile && f.canExecute() }
    }
    fun supported(context: Context) = "arm64-v8a" in Build.SUPPORTED_ABIS &&
        File(context.applicationInfo.nativeLibraryDir, "libproot.so").isFile

    @Synchronized
    fun install(context: Context) {
        check(supported(context)) { "Yerleşik Ubuntu 64 bit ARM Android gerektirir." }
        if (installed(context)) return
        val base = context.noBackupFilesDir
        check(base.usableSpace > 570_000_000L) { "Ubuntu için en az 570 MB boş alan gerekli." }
        val tmp = Files.createTempDirectory(base.toPath(), "ubuntu-install-").toFile()
        try {
            context.assets.open("ubuntu/arm64.ubimg").use { UbuntuImage.unpack(it, tmp) }
            File(tmp, "etc/hosts").writeText("127.0.0.1 localhost\n::1 localhost\n")
            File(tmp, "root").mkdirs()
            val dest = root(context)
            if (dest.exists()) {
                val bin = File(dest, "usr/local/bin").canonicalFile
                check(bin.path == File(dest, "usr/local/bin").absolutePath && File(dest, "bin/bash").canExecute() &&
                    File(dest, "usr/bin/env").canExecute()) { "Ubuntu kurulumu hasarlı. Kullanıcı dosyalarını korumak için onarım durduruldu." }
                bin.mkdirs()
                check(File(tmp, "usr/local/bin/opencode").renameTo(File(bin, "opencode"))) { "OpenCode onarılamadı." }
            } else check(tmp.renameTo(dest)) { "Ubuntu kurulumu tamamlanamadı." }
            check(installed(context)) { "Ubuntu paketinde çalıştırılabilir dosyalar eksik." }
        } finally {
            if (tmp.exists()) Files.walk(tmp.toPath()).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
    }

    fun process(context: Context, command: String, privateHome: File? = null): ProcessBuilder {
        check(installed(context)) { "Önce terminalden Ubuntu’yu kurun." }
        val root = root(context)
        val lib = File(context.applicationInfo.nativeLibraryDir)
        val work = File(context.cacheDir, "ubuntu-runtime").apply { mkdirs() }
        val alias = File(work, "libtalloc.so.2")
        if (!alias.exists()) synchronized(this) {
            if (!alias.exists()) Files.createSymbolicLink(alias.toPath(), File(lib, "libtalloc.so").toPath())
        }
        val dns = runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching null
            cm.getLinkProperties(cm.activeNetwork)?.dnsServers?.mapNotNull { it.hostAddress }
        }.getOrNull().orEmpty()
        if (dns.isNotEmpty()) File(work, "resolv.conf").writeText(dns.joinToString("\n", postfix="\n") { "nameserver $it" })
        val argv = mutableListOf(File(lib, "libproot.so").path, "--link2symlink", "--kill-on-exit", "-0", "-r", root.path,
            "-b", "/dev", "-b", "/proc", "-b", "/sys", "-w", "/root")
        if (privateHome != null) argv.addAll(listOf("-b", "${privateHome.absolutePath}:/root"))
        if (dns.isNotEmpty()) argv.addAll(listOf("-b", "${work.path}/resolv.conf:/etc/resolv.conf"))
        argv.addAll(listOf("/usr/bin/env", "-i", "HOME=/root", "USER=root", "LANG=C.UTF-8",
            "PATH=/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin", "TMPDIR=/tmp", "SHELL=/bin/bash", "TERM=dumb", "OPENCODE_DISABLE_AUTOUPDATE=1",
            "/bin/bash", "-c", command))
        return ProcessBuilder(argv).directory(work).redirectErrorStream(true).apply {
            environment().apply {
                clear()
                put("LD_LIBRARY_PATH", "${lib.path}:${work.path}")
                put("PROOT_LOADER", File(lib, "libprootloader.so").path)
                put("PROOT_TMP_DIR", work.path)
                put("TMPDIR", work.path)
                put("PATH", "/system/bin")
            }
        }
    }
}
