package com.sweak.qralarm.eink.shizuku

import androidx.annotation.Keep
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * Started by Shizuku in its own process with the shell (adb) user, so it can run `pm grant`,
 * `appops`, `dumpsys deviceidle` and `settings put` for this app. It never touches app state.
 */
@Keep
class ShellUserService : IShellService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun exec(command: String): String {
        return try {
            val process = ProcessBuilder("sh", "-c", command)
                .redirectErrorStream(true)
                .start()
            // Read on another thread so a hung command can't block past the timeout:
            val output = StringBuilder()
            val reader = thread(isDaemon = true) {
                try {
                    val text = process.inputStream.bufferedReader().use { it.readText() }
                    synchronized(output) { output.append(text) }
                } catch (_: Exception) {
                }
            }
            val finished = process.waitFor(15, TimeUnit.SECONDS)
            if (!finished) process.destroyForcibly()
            reader.join(1_000)
            val exitCode = if (finished) process.exitValue() else -1
            val text = synchronized(output) { output.toString().trim() }
            "$exitCode\n${if (finished) text else "Timed out. $text".trim()}"
        } catch (exception: Exception) {
            "-1\n${exception.message ?: exception.javaClass.simpleName}"
        }
    }
}
