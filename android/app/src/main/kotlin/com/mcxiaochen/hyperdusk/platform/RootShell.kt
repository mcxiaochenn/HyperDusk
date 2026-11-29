package com.mcxiaochen.hyperdusk.platform

import android.util.Log
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/**
 * 通过 Root Shell（`su`）重启目标作用域进程。
 *
 * 仅允许重启 [HyperDuskKeys.MODULE_SCOPES] 白名单内的作用域：
 * - 普通应用/系统界面包名：使用 `am force-stop <pkg>`（失败时兜底 `killall <pkg>`）；
 * - `system`（`system_server`）：使用 `setprop ctl.restart zygote` 执行软重启。
 */
internal object RootShell {

    private const val COMMAND_TIMEOUT_SECONDS = 8L

    fun restartScopes(requestedScopes: List<String>): Map<String, Any?> {
        val validScopes = requestedScopes
            .map { it.trim() }
            .filter { it in HyperDuskKeys.MODULE_SCOPES }
            .distinct()

        if (validScopes.isEmpty()) {
            return resultMap(
                ok = false,
                noRoot = false,
                succeeded = emptyList(),
                failed = emptyList(),
                message = "未选择可重启的有效作用域。",
            )
        }

        if (!hasRootAccess()) {
            return resultMap(
                ok = false,
                noRoot = true,
                succeeded = emptyList(),
                failed = validScopes,
                message = "未获取到 Root 权限，请在框架管理器中手动重启作用域。",
            )
        }

        val succeeded = mutableListOf<String>()
        val failed = mutableListOf<String>()

        // 非 system 作用域先执行，避免 zygote 重启中断后续命令
        val appScopes = validScopes.filter { it != HyperDuskKeys.PKG_SYSTEM }
        val restartSystem = HyperDuskKeys.PKG_SYSTEM in validScopes

        for (pkg in appScopes) {
            if (restartPackage(pkg)) {
                succeeded.add(pkg)
            } else {
                failed.add(pkg)
            }
        }

        if (restartSystem) {
            if (runSu("setprop ctl.restart zygote")) {
                succeeded.add(HyperDuskKeys.PKG_SYSTEM)
            } else {
                failed.add(HyperDuskKeys.PKG_SYSTEM)
            }
        }

        val ok = failed.isEmpty()
        val message = when {
            ok && succeeded.size == 1 -> "已重启 ${succeeded.first()}"
            ok -> "已重启 ${succeeded.size} 个作用域"
            succeeded.isEmpty() -> "重启作用域失败：${failed.joinToString("、")}"
            else -> "部分重启成功（失败：${failed.joinToString("、")}）"
        }

        return resultMap(
            ok = ok,
            noRoot = false,
            succeeded = succeeded,
            failed = failed,
            message = message,
        )
    }

    private fun restartPackage(packageName: String): Boolean {
        if (!isSafePackageToken(packageName)) return false
        if (runSu("am force-stop $packageName")) return true
        return runSu("killall $packageName")
    }

    private fun isSafePackageToken(value: String): Boolean =
        value.isNotEmpty() && value.all { it.isLetterOrDigit() || it == '.' || it == '_' }

    private fun hasRootAccess(): Boolean {
        val output = execSu("id") ?: return false
        return output.contains("uid=0")
    }

    private fun runSu(command: String): Boolean = execSu(command) != null

    private fun execSu(command: String): String? {
        var process: Process? = null
        return try {
            process = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            val finished = process.waitFor(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                Log.w(HyperDuskKeys.TAG, "su command timed out: $command")
                return null
            }
            val output = BufferedReader(InputStreamReader(process.inputStream)).use { it.readText() }
            if (process.exitValue() == 0) output else null
        } catch (t: Throwable) {
            Log.w(HyperDuskKeys.TAG, "su command failed: $command", t)
            null
        } finally {
            process?.destroy()
        }
    }

    private fun resultMap(
        ok: Boolean,
        noRoot: Boolean,
        succeeded: List<String>,
        failed: List<String>,
        message: String,
    ): Map<String, Any?> = mapOf(
        "ok" to ok,
        "noRoot" to noRoot,
        "succeeded" to succeeded,
        "failed" to failed,
        "message" to message,
    )
}
