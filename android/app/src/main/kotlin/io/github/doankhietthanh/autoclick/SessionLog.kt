package io.github.doankhietthanh.autoclick

import android.content.Context
import android.util.Log
import io.github.doankhietthanh.autoclick.engine.Logger
import java.io.Closeable
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One log file per run in the app's external files dir, readable with
 * `adb pull /sdcard/Android/data/io.github.doankhietthanh.autoclick/files/logs`.
 */
class SessionLog private constructor(val file: File) : Logger, Closeable {
    private val writer = file.bufferedWriter()
    private val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    @Synchronized
    override fun log(message: String) {
        Log.i(TAG, message)
        writer.appendLine("${time.format(Date())} $message")
        writer.flush()
    }

    @Synchronized
    override fun close() {
        writer.close()
    }

    companion object {
        private const val TAG = "LyftAutoClick"

        fun dir(context: Context): File =
            (context.getExternalFilesDir("logs") ?: File(context.filesDir, "logs")).also { it.mkdirs() }

        fun open(context: Context): SessionLog {
            val name = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            return SessionLog(File(dir(context), "session-$name.log"))
        }

        fun latest(context: Context): File? =
            dir(context).listFiles { f -> f.name.endsWith(".log") }?.maxByOrNull { it.lastModified() }
    }
}
