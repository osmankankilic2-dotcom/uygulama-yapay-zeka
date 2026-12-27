package com.aslan.assistant.service
import java.io.File
import java.util.zip.ZipFile
fun main(args: Array<String>) {
    val dest = kotlin.io.path.createTempDirectory("verify-ubuntu-").toFile()
    ZipFile(args.first()).use { apk ->
        val img = apk.getEntry("assets/ubuntu/arm64.ubimg")
        check(img.size == File("app/src/main/assets/ubuntu/arm64.ubimg").length())
        UbuntuImage.unpack(apk.getInputStream(img), dest)
        for (name in listOf("proot", "prootloader", "android-shmem", "talloc")) {
            check(apk.getEntry("lib/arm64-v8a/lib$name.so") != null)
        }
    }
    check(File(dest, "bin/bash").canExecute())
    check(File(dest, "usr/local/bin/opencode").canExecute())
    println(File(dest,"etc/os-release").readLines().first())
    println(dest)
}
