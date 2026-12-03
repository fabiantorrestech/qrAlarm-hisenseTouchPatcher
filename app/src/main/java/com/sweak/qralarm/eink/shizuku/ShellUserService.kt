package com.sweak.qralarm.eink.shizuku

import androidx.annotation.Keep
import java.util.concurrent.TimeUnit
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
            val output = process.inputStream.bufferedReader().use { it.readText() }
            val finished = process.waitFor(15, TimeUnit.SECONDS)
            val exitCode = if (finished) process.exitValue() else -1
            "$exitCode\n${output.trim()}"
        } catch (exception: Exception) {
            "-1\n${exception.message ?: exception.javaClass.simpleName}"
        }
    }
}
