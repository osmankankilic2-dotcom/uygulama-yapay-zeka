package com.aslan.assistant.service

import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Paths
import java.util.zip.GZIPInputStream

/** Reads only the image distributed with the signed application. Links come last. */
internal object UbuntuImage {
    fun unpack(input: InputStream, dir: File) {
        require(dir.isDirectory && dir.list()?.isEmpty() == true)
        val buffer = ByteArray(128 * 1024)
        var links = false
        DataInputStream(GZIPInputStream(input, buffer.size).buffered(buffer.size)).use { data ->
            while (true) {
                val kind = data.readUnsignedByte()
                if (kind == 0) break
                require(kind in 1..4 && (!links || kind == 2))
                val length = data.readUnsignedShort()
                val size = data.readInt()
                require(length in 1..4096 && size in 0..350_000_000)
                val name = ByteArray(length).also(data::readFully).decodeToString()
                require(!name.startsWith('/') && ".." !in name.split('/'))
                val file = File(dir, name)
                require(file.canonicalPath.startsWith(dir.canonicalPath + "/"))
                file.parentFile?.mkdirs()
                when (kind) {
                    1 -> { require(size == 0); file.mkdirs() }
                    2 -> {
                        links = true
                        require(size in 1..4096)
                        val target = ByteArray(size).also(data::readFully).decodeToString()
                        Files.createSymbolicLink(file.toPath(), Paths.get(target))
                    }
                    else -> {
                        var remaining = size
                        file.outputStream().use { out ->
                            while (remaining > 0) {
                                val n = minOf(remaining, buffer.size)
                                data.readFully(buffer, 0, n)
                                out.write(buffer, 0, n)
                                remaining -= n
                            }
                        }
                        if (kind == 3) check(file.setExecutable(true, true))
                    }
                }
            }
            check(data.read() == -1)
        }
    }
}
