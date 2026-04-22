package com.fadevt.kismetcompanion

import android.content.Context
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Append-only structured log for dev analysis. Lives at
 *   $externalFilesDir/devlog.log
 * so it can be pulled over ADB via:
 *   adb pull /sdcard/Android/data/com.fadevt.kismetcompanion/files/devlog.log .
 *
 * Format is one event per line:
 *   [ISO-UTC] [tag] key=val key=val ...
 *
 * Values are escaped if they contain spaces or quotes. Writes happen on a
 * background thread fed by a lock-free queue — callers never block.
 */
object DevLog {

    private const val TAG = "DevLog"
    private const val FILE_NAME = "devlog.log"
    private const val ROTATE_BYTES = 20L * 1024 * 1024

    private val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    @Volatile private var enabled = false
    private val queue = ConcurrentLinkedQueue<String>()
    private val running = AtomicBoolean(false)
    private var logFile: File? = null

    fun init(ctx: Context) {
        if (enabled) return
        val dir = ctx.getExternalFilesDir(null) ?: ctx.filesDir
        logFile = File(dir, FILE_NAME)
        enabled = true
        ensureWriterStarted()
        event(
            "boot",
            "version" to BuildConfig.VERSION_NAME,
            "versionCode" to BuildConfig.VERSION_CODE,
            "android_sdk" to android.os.Build.VERSION.SDK_INT,
            "android_release" to android.os.Build.VERSION.RELEASE,
            "device" to android.os.Build.DEVICE,
            "model" to android.os.Build.MODEL,
            "brand" to android.os.Build.BRAND,
        )
    }

    fun event(tag: String, vararg pairs: Pair<String, Any?>) {
        if (!enabled) return
        val ts = iso.format(Date())
        val body = pairs.joinToString(" ") { (k, v) -> "$k=${encode(v)}" }
        val line = "[$ts] [$tag] $body"
        queue.offer(line)
        // Also spray it to logcat so we can watch in real time via adb logcat.
        Log.d(TAG, line)
        ensureWriterStarted()
    }

    fun event(tag: String, msg: String) {
        event(tag, "msg" to msg)
    }

    private fun ensureWriterStarted() {
        if (running.compareAndSet(false, true)) {
            thread(name = "DevLogWriter", isDaemon = true) {
                try {
                    drain()
                } finally {
                    running.set(false)
                    if (queue.isNotEmpty()) ensureWriterStarted()
                }
            }
        }
    }

    private fun drain() {
        val file = logFile ?: return
        rotateIfNeeded(file)
        PrintWriter(file.outputStream().also { it.channel.position(file.length()) }.bufferedWriter()).use { out ->
            while (true) {
                val line = queue.poll() ?: break
                out.println(line)
                out.flush()
            }
        }
    }

    private fun rotateIfNeeded(file: File) {
        if (!file.exists() || file.length() < ROTATE_BYTES) return
        val rotated = File(file.parentFile, "$FILE_NAME.1")
        runCatching { if (rotated.exists()) rotated.delete() }
        runCatching { file.renameTo(rotated) }
    }

    private fun encode(v: Any?): String {
        val s = v?.toString() ?: "null"
        val needsQuote = s.isEmpty() || s.any { it.isWhitespace() || it == '=' || it == '"' }
        return if (!needsQuote) s else "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }
}
