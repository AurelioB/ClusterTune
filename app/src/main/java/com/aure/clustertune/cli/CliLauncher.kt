package com.aure.clustertune.cli

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException

/**
 * Publishes the `clustertune` launcher in ClusterTune's app-specific external storage, which the
 * ADB shell can read and Android deletes when ClusterTune is uninstalled, so nothing is left
 * behind. Shared storage cannot hold executables, so it is run as
 * `adb shell sh /sdcard/Android/data/<package>/files/clustertune COMMAND`.
 */
internal object CliLauncher {
    const val FILE_NAME = "clustertune"

    /** Writes the launcher if it is missing or outdated; safe to call on every process start. */
    fun publish(context: Context) {
        val directory = context.getExternalFilesDir(null) ?: return
        val file = File(directory, FILE_NAME)
        val script = script(context.packageName, file.absolutePath)
        try {
            if (file.isFile && file.readText() == script) return
            val temporary = File(directory, "$FILE_NAME.tmp")
            temporary.writeText(script)
            if (!temporary.renameTo(file)) throw IOException("Could not replace $file")
        } catch (failure: IOException) {
            Log.w("ClusterTuneCli", "Could not publish the command-line launcher", failure)
        }
    }

    /**
     * Finds ClusterTune's current APK on every run, so updates never leave the launcher stale,
     * and starts [Main] from it as the shell user.
     */
    internal fun script(packageName: String, path: String): String = """
        |#!/system/bin/sh
        |# ClusterTune command line, kept up to date by ClusterTune and removed with it.
        |# Usage: adb shell sh $path help
        |apk=${'$'}(pm path $packageName 2>/dev/null | head -n 1)
        |apk=${'$'}{apk#package:}
        |if [ -z "${'$'}apk" ]; then
        |    echo "clustertune: ClusterTune ($packageName) is not installed" >&2
        |    exit 4
        |fi
        |CLUSTERTUNE_PACKAGE=$packageName CLASSPATH="${'$'}apk" exec app_process /system/bin ${Main::class.java.name} "${'$'}@"
        |""".trimMargin()
}
