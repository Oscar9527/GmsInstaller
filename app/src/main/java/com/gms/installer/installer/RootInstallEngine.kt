package com.gms.installer.installer

import android.os.Build
import com.gms.installer.model.InstallerException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.IOException
import kotlin.coroutines.coroutineContext

class RootInstallEngine {
    suspend fun isRootAvailable(): Boolean = try {
        val result = execute("id", timeoutMs = ROOT_CHECK_TIMEOUT_MS)
        result.exitCode == 0 && ROOT_UID.containsMatchIn(result.output)
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }

    suspend fun install(expectedPackage: String, apkFiles: List<File>, isSystemUninstalled: Boolean): Result<String> {
        return try {
            require(PACKAGE_NAME.matches(expectedPackage)) { "无效的目标包名" }
            val activationFailure = if (isSystemUninstalled) {
                try {
                    execute("pm install-existing --user 0 $expectedPackage").requireSuccess {
                        it.lineSequence().any { line -> line.trim() == "Package $expectedPackage installed for user: 0" } ||
                            hasPmSuccess(it)
                    }
                    return Result.success("已启用系统内置组件")
                } catch (error: IOException) {
                    error
                }
            } else null
            if (apkFiles.isEmpty()) throw activationFailure ?: InstallerException("没有可安装的 APK")
            installApks(apkFiles)
            Result.success("Root 静默安装成功")
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    private suspend fun installApks(apkFiles: List<File>) {
        require(apkFiles.all { it.isFile && it.length() > 0 }) { "安装文件不存在或为空" }
        var sessionId: Int? = null
        var committed = false
        try {
            val id = withContext(NonCancellable) {
                val created = execute("pm install-create -r -d --user 0")
                created.requireSuccess { parseSessionId(it) != null }
                checkNotNull(parseSessionId(created.output)).also { sessionId = it }
            }
            for ((index, apk) in apkFiles.withIndex()) {
                coroutineContext.ensureActive()
                val name = if (index == 0) "base.apk" else "split_$index.apk"
                execute("pm install-write -S ${apk.length()} $id $name -", apk).requireSuccess(::hasPmSuccess)
            }
            execute("pm install-commit $id").requireSuccess(::hasPmSuccess)
            committed = true
        } finally {
            val abandonedId = sessionId
            if (!committed && abandonedId != null) {
                withContext(NonCancellable) {
                    runCatching { execute("pm install-abandon $abandonedId", timeoutMs = ROOT_CHECK_TIMEOUT_MS) }
                }
            }
        }
    }

    private suspend fun execute(
        command: String,
        input: File? = null,
        timeoutMs: Long = PM_TIMEOUT_MS,
    ): CommandResult = withContext(Dispatchers.IO) {
        try {
            withTimeout(timeoutMs) {
                val process = startSu(command)
                try {
                    val output = async {
                        runInterruptible { process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText().trim() } }
                    }
                    val write = async {
                        try {
                            runInterruptible {
                                process.outputStream.use { stdin -> input?.inputStream()?.use { it.copyTo(stdin) } }
                            }
                            null
                        } catch (error: IOException) {
                            error
                        }
                    }
                    val exitCode = runInterruptible { process.waitFor() }
                    CommandResult(exitCode, output.await(), write.await())
                } finally {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) process.destroyForcibly()
                    else process.destroy()
                }
            }
        } catch (error: TimeoutCancellationException) {
            coroutineContext.ensureActive()
            throw InstallerException("Root 命令执行超时", error)
        }
    }

    private fun startSu(command: String): Process {
        fun start(executable: String) = ProcessBuilder(executable, "-c", command).redirectErrorStream(true).start()
        return try {
            start("su")
        } catch (error: IOException) {
            val kernelSu = "/product/bin/su"
            if (!File(kernelSu).canExecute()) throw error
            start(kernelSu)
        }
    }

    private data class CommandResult(val exitCode: Int, val output: String, val inputError: IOException?) {
        fun requireSuccess(isSuccess: (String) -> Boolean) {
            if (exitCode != 0 || !isSuccess(output)) {
                throw InstallerException("Root 命令失败（退出码 $exitCode）", inputError)
            }
            inputError?.let { throw it }
        }
    }

    private companion object {
        const val ROOT_CHECK_TIMEOUT_MS = 3_000L
        const val PM_TIMEOUT_MS = 120_000L
        val PACKAGE_NAME = Regex("""[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)+""")
        val ROOT_UID = Regex("""(?:^|\s)uid=0(?:\(|\s|$)""")
    }
}

private val sessionIdPattern = Regex("""^Success:\s*created install session\s*\[(\d+)]$""")

internal fun parseSessionId(output: String): Int? =
    output.lineSequence().mapNotNull { sessionIdPattern.matchEntire(it.trim())?.groupValues?.get(1)?.toIntOrNull() }
        .firstOrNull()

internal fun hasPmSuccess(output: String): Boolean =
    output.lineSequence().map { it.trim() }.any { it == "Success" || it.startsWith("Success:") }
