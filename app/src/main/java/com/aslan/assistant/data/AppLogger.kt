package com.aslan.assistant.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

@Serializable
enum class LogLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR
}

@Serializable
data class LogEntry(
    val id: Long,
    val timestampMs: Long,
    val level: LogLevel,
    val tag: String,
    val message: String
)

object AppLogger {
    private const val MAX_ENTRIES = 500
    private const val LOG_FILE_NAME = "aslan_logs.jsonl"
    private const val ANDROID_LOG_PREFIX = "AslanAI/"

    private val json = Json { ignoreUnknownKeys = true }
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val idGenerator = AtomicLong(1L)
    private val lock = Any()

    private var logFile: File? = null
    private val buffer = ArrayDeque<LogEntry>(MAX_ENTRIES)

    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    fun init(context: Context) {
        val file = File(context.applicationContext.filesDir, LOG_FILE_NAME)
        synchronized(lock) {
            logFile = file
            buffer.clear()
            if (file.exists()) {
                runCatching {
                    val lines = file.readLines().takeLast(MAX_ENTRIES)
                    var maxId = 0L
                    for (line in lines) {
                        if (line.isBlank()) continue
                        runCatching { json.decodeFromString<LogEntry>(line) }
                            .getOrNull()
                            ?.let { entry ->
                                buffer.addLast(entry)
                                if (entry.id > maxId) maxId = entry.id
                            }
                    }
                    idGenerator.set(maxId + 1L)
                }
            }
            _entries.value = buffer.toList().asReversed()
        }
    }

    fun debug(tag: String, message: String) = log(LogLevel.DEBUG, tag, message)

    fun info(tag: String, message: String) = log(LogLevel.INFO, tag, message)

    fun warn(tag: String, message: String) = log(LogLevel.WARN, tag, message)

    fun error(tag: String, message: String, throwable: Throwable? = null) {
        val fullMessage = if (throwable != null) {
            val detail = throwable.message?.takeIf { it.isNotBlank() } ?: throwable::class.java.simpleName
            "$message ($detail)"
        } else {
            message
        }
        log(LogLevel.ERROR, tag, fullMessage)
    }

    fun clear() {
        val targetFile: File?
        synchronized(lock) {
            buffer.clear()
            _entries.value = emptyList()
            targetFile = logFile
        }
        if (targetFile != null) {
            ioExecutor.execute {
                runCatching { targetFile.writeText("") }
            }
        }
    }

    fun formatTimestamp(timestampMs: Long): String {
        val formatter = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        return formatter.format(Date(timestampMs))
    }

    fun exportPlainText(): String {
        val snapshot = synchronized(lock) { buffer.toList() }
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        return snapshot.joinToString("\n") { entry ->
            "${formatter.format(Date(entry.timestampMs))} [${entry.level}] ${entry.tag}: ${entry.message}"
        }
    }

    private fun log(level: LogLevel, tag: String, message: String) {
        val entry = LogEntry(
            id = idGenerator.getAndIncrement(),
            timestampMs = System.currentTimeMillis(),
            level = level,
            tag = tag,
            message = message
        )

        try {
            when (level) {
                LogLevel.DEBUG -> Log.d(ANDROID_LOG_PREFIX + tag, message)
                LogLevel.INFO -> Log.i(ANDROID_LOG_PREFIX + tag, message)
                LogLevel.WARN -> Log.w(ANDROID_LOG_PREFIX + tag, message)
                LogLevel.ERROR -> Log.e(ANDROID_LOG_PREFIX + tag, message)
            }
        } catch (_: Throwable) {
            // Safe no-op under local JVM unit tests where android.util.Log is stubbed.
        }

        val snapshotForDisk: List<LogEntry>?
        val targetFile: File?
        synchronized(lock) {
            if (buffer.size >= MAX_ENTRIES) {
                buffer.removeFirst()
            }
            buffer.addLast(entry)
            _entries.value = buffer.toList().asReversed()
            targetFile = logFile
            snapshotForDisk = if (buffer.size == MAX_ENTRIES) buffer.toList() else null
        }

        if (targetFile != null) {
            ioExecutor.execute {
                runCatching {
                    if (snapshotForDisk != null) {
                        val content = snapshotForDisk.joinToString("\n") { json.encodeToString(it) } + "\n"
                        targetFile.writeText(content)
                    } else {
                        targetFile.appendText(json.encodeToString(entry) + "\n")
                    }
                }
            }
        }
    }
}
