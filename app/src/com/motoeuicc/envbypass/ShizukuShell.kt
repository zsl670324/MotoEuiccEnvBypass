package com.motoeuicc.envbypass

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import moe.shizuku.api.BinderContainer
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader

/** Shizuku shell 执行器：执行环境配置命令（飞行模式/时区/Wi-Fi/权限）。不触碰任何 eSIM 数据。 */
object ShizukuShell {

    private const val MANAGER_AUTHORITY = "moe.shizuku.privileged.api.shizuku"
    private const val EXTRA_KEY = "moe.shizuku.privileged.api.intent.extra.BINDER"

    fun available(): Boolean = try { Shizuku.pingBinder() } catch (t: Throwable) { false }

    /**
     * 主动拉取 binder（绕开 server 推送机制）：调用 Shizuku 管理器的公开 Provider
     * content://moe.shizuku.privileged.api.shizuku 的 getBinder 方法，
     * 拿到 BinderContainer 后喂给官方 API（onBinderReceived 会完成 attach 握手）。
     * 这是官方 API 多进程支持的同款通道，server 运行时即可用，无需重启 App。
     */
    fun pullBinder(context: Context): String {
        if (available()) return "binder 已就绪，无需拉取"
        return try {
            val out = context.contentResolver.call(
                Uri.parse("content://$MANAGER_AUTHORITY"), "getBinder", null, Bundle())
            if (out == null) return "拉取失败：manager Provider 返回 null（manager 进程内无 binder，server 可能未运行）"
            out.classLoader = BinderContainer::class.java.classLoader
            val container = out.getParcelable<BinderContainer>(EXTRA_KEY)
            val binder = container?.binder
            if (binder == null) {
                "拉取失败：BinderContainer 无 binder（server 未运行或 manager 冻结）"
            } else {
                Shizuku.onBinderReceived(binder, context.packageName)
                if (available()) "binder 拉取成功 ✓ pingBinder=true"
                else "binder 已收到但 attach 握手未完成（onBinderReceived 已调用）"
            }
        } catch (t: Throwable) {
            "拉取异常 ${t.javaClass.simpleName}: ${t.message}"
        }
    }

    fun permission(): Int = try { Shizuku.checkSelfPermission() } catch (t: Throwable) { -3 }

    fun requestPermission() {
        try { Shizuku.requestPermission(1) } catch (_: Throwable) {}
    }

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
            if (sb.isBlank()) sb.append("[执行成功/无输出]")
            sb.toString()
        } catch (t: Throwable) {
            "[error] ${t.javaClass.simpleName}: ${t.message}"
        }
    }
}
