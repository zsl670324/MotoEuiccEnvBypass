package com.motoeuicc.diagnostic

import android.os.ParcelFileDescriptor
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * Shizuku shell 执行器。
 *
 * 只执行只读命令（getprop / service check / dumpsys / appops get / pm path / id 等）。
 * 本工具不执行任何写入、下载、删除或修改 eSIM 数据的命令。
 */
object ShizukuShell {

    fun available(): Boolean = try { Shizuku.pingBinder() } catch (t: Throwable) { false }

    fun version(): Int = try { Shizuku.getVersion() } catch (t: Throwable) { -1 }

    /** 0 = granted, 其它 = 未授权 */
    fun permission(): Int = try { Shizuku.checkSelfPermission() } catch (t: Throwable) { -3 }

    fun requestPermission() {
        try { Shizuku.requestPermission(1) } catch (t: Throwable) { /* 由调用方日志体现 */ }
    }

    fun uid(): Int = try { Shizuku.getUid() } catch (t: Throwable) { -1 }

    /**
     * 以 shell 身份执行命令并返回合并输出。
     * 全部输出捕获在内存中，不落盘。
     */
    fun exec(command: String): String {
        if (!available()) return "[error] Shizuku binder 不可用（未启动或未授权）"
        val binder = Shizuku.getBinder() ?: return "[error] Shizuku binder 为 null"
        val service = IShizukuService.Stub.asInterface(binder)
            ?: return "[error] IShizukuService.asInterface 失败"
        return try {
            val proc = service.newProcess(arrayOf("sh", "-c", command), null, null)
            val out = BufferedReader(
                InputStreamReader(ParcelFileDescriptor.AutoCloseInputStream(proc.inputStream))
            ).use { it.readText() }
            val err = BufferedReader(
                InputStreamReader(ParcelFileDescriptor.AutoCloseInputStream(proc.errorStream))
            ).use { it.readText() }
            proc.waitFor()
            val sb = StringBuilder(out.trim('\n', '\r'))
            if (err.isNotBlank()) sb.append("\n[stderr] ").append(err.trim('\n', '\r'))
            if (sb.isBlank()) sb.append("[无输出/命令执行成功]")
            sb.toString()
        } catch (t: Throwable) {
            "[error] ${t.javaClass.simpleName}: ${t.message}"
        }
    }
}
