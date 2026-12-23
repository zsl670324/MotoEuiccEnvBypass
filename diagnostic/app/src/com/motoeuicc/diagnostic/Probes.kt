package com.motoeuicc.diagnostic

import android.content.Context
import android.os.Build
import android.se.omapi.SEService
import android.telephony.euicc.EuiccManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 只读诊断探针集合。
 *
 * 硬性约束（Diagnostic 版）：
 *  - 不执行 Profile 下载 / 删除 / 启用 / 禁用 / 删除激活码等任何写操作；
 *  - 不调用 EuiccCardManager 的写方法；
 *  - OMAPI 仅枚举 reader，不 openLogicalChannel，不发 APDU；
 *  - 所有 shell 命令均为只读（getprop / service check / dumpsys / appops get / pm path / id / command -v）。
 */
object Probes {

    /** EID/ICCID 脱敏：保留前 8 后 4，中间打码 */
    fun maskId(raw: String?): String? {
        if (raw == null) return null
        val s = raw.trim()
        if (s.length <= 12) return s
        return s.substring(0, 8) + "*".repeat(s.length - 12) + s.substring(s.length - 4)
    }

    /** 扫描 32 位 EID（89 开头）并脱敏 */
    private val EID_REGEX = Regex("(?<!\\d)(89\\d{30})(?!\\d)")

    fun runAll(ctx: Context, log: (String) -> Unit) {
        log("========== [1/8] 设备与系统属性 ==========")
        probeDeviceProps(log)

        log("")
        log("========== [2/8] Root / 解锁状态检测 ==========")
        probeRootAndUnlock(log)

        log("")
        log("========== [3/8] Shizuku 运行环境 ==========")
        probeShizuku(log)

        log("")
        log("========== [4/8] EuiccManager（app 层，无特权） ==========")
        probeEuiccManager(ctx, log)

        log("")
        log("========== [5/8] UICC/eUICC 卡与 cardId 识别（dumpsys isub） ==========")
        probeCards(log)

        log("")
        log("========== [6/8] Secure Element HAL 服务检测 ==========")
        probeSeHal(log)

        log("")
        log("========== [7/8] OMAPI reader 枚举（仅枚举，不发 APDU） ==========")
        probeOmapi(ctx, log)

        log("")
        log("========== [8/8] shell 权限审计 + Motorola EuiccMoto ==========")
        probeShellPerms(log)
        probeMotoLpa(log)

        log("")
        log("== 诊断完成。本工具全程只读，未执行任何 Profile 写操作 ==")
    }

    private fun probeDeviceProps(log: (String) -> Unit) {
        log("Build.MODEL      = ${Build.MODEL}")
        log("Build.DEVICE     = ${Build.DEVICE}")
        log("Build.VERSION.SDK_INT = ${Build.VERSION.SDK_INT}")
        log("Build.FINGERPRINT = ${Build.FINGERPRINT}")
        log("Build.TAGS       = ${Build.TAGS}")
        val props = listOf(
            "ro.boot.flash.locked", "ro.boot.verifiedbootstate", "ro.boot.vbmeta.device_state",
            "sys.oem_unlock_allowed", "ro.oem_unlock_supported", "ro.boot.warranty_bit",
            "ro.warranty_bit", "ro.build.version.incremental", "ro.build.version.release_or_codename",
            "ro.build.date.utc", "ro.product.model", "ro.product.device",
            "ro.build.user", "ro.build.host"
        )
        log("-- getprop（经 Shizuku shell）--")
        for (p in props) {
            val v = ShizukuShell.exec("getprop $p")
            log("$p = $v")
        }
        log("SELinux = ${ShizukuShell.exec("getenforce")}")
    }

    private fun probeRootAndUnlock(log: (String) -> Unit) {
        val cmd = """
            echo "uid: $(id -u) / context: $(id -Z 2>/dev/null || id)"
            echo "su 可用: $(command -v su || echo 无)"
            echo "magisk 目录: $(ls -d /data/adb/magisk 2>/dev/null || echo 无)"
            echo "KernelSU 目录: $(ls -d /data/adb/ksu 2>/dev/null || echo 无)"
            echo "APatch 目录: $(ls -d /data/adb/ap 2>/dev/null || echo 无)"
        """.trimIndent().replace("\n", "; ")
        log(ShizukuShell.exec(cmd))

        val flashLocked = ShizukuShell.exec("getprop ro.boot.flash.locked").trim()
        val oemUnlock = ShizukuShell.exec("getprop sys.oem_unlock_allowed").trim()
        log("-- BL 解锁资格判定 --")
        log("ro.boot.flash.locked      = $flashLocked  (1=锁定, 0=已解锁)")
        log("sys.oem_unlock_allowed    = $oemUnlock  (1=系统允许 fastboot flashing unlock)")
        log("结论: " + when {
            oemUnlock == "1" -> "系统标记允许解锁【已经验证】—— 仍需 fastboot flashing get_unlock_ability 与官方渠道确认"
            oemUnlock == "0" -> "系统标记【不允许】OEM 解锁【已经验证】"
            else -> "属性不可读，需在 fastboot 模式实测 flashing get_unlock_ability【尚未验证】"
        })
    }

    private fun probeShizuku(log: (String) -> Unit) {
        log("pingBinder = ${ShizukuShell.available()}")
        log("Shizuku server version = ${ShizukuShell.version()}")
        log("Shizuku server uid     = ${ShizukuShell.uid()}")
        log("本 app 权限状态        = ${ShizukuShell.permission()} (0=granted)")
        log("shell 上下文 = ${ShizukuShell.exec("id")}")
    }

    private fun probeEuiccManager(ctx: Context, log: (String) -> Unit) {
        val em = ctx.getSystemService(Context.EUICC_SERVICE) as? EuiccManager
        if (em == null) { log("EuiccManager 获取失败"); return }
        log("EuiccManager.isEnabled = ${em.isEnabled}")
        try {
            log("EID (app 层) = ${maskId(em.eid)}")
        } catch (t: Throwable) {
            log("EID (app 层) 读取被拒: ${t.javaClass.simpleName}: ${t.message}")
            log("  ↑ 普通 app 无 WRITE_EMBEDDED_SUBSCRIPTIONS 属预期；shell 身份此前已验证可读 EID【已经验证】")
        }
    }

    private fun probeCards(log: (String) -> Unit) {
        val dump = ShizukuShell.exec("dumpsys isub")
        val lines = dump.lines()
        val cardLines = lines.filter {
            it.contains("UiccCardInfo") || it.contains("isEuicc") ||
            it.contains("mCardId") || it.contains("isRemovable") || it.contains("EID")
        }
        if (cardLines.isEmpty()) {
            log("dumpsys isub 未返回 UiccCardInfo 行（或 Shizuku 不可用）")
            log("dumpsys 原始输出前 5 行: " + lines.take(5).joinToString(" | "))
            return
        }
        log("-- UiccCardInfo 原始行（已过滤） --")
        cardLines.forEach { log(it.trim()) }

        log("-- cardId 分类 --")
        val eidHits = EID_REGEX.findAll(dump).map { it.value }.distinct().toList()
        eidHits.forEach { log("EID(脱敏) = ${maskId(it)}") }
        if (eidHits.isEmpty()) log("dumpsys 未发现 EID 明文（系统可能未输出，属正常）")

        // UiccCardInfo 行内解析 mCardId/mIsEuicc/mIsRemovable
        val lineRe = Regex("mCardId=(\\d+)")
        val euiccRe = Regex("mIsEuicc=(true|false)")
        val remRe = Regex("mIsRemovable=(true|false)")
        var foundAny = false
        for (line in cardLines) {
            val cid = lineRe.find(line)?.groupValues?.get(1) ?: continue
            val isEuicc = euiccRe.find(line)?.groupValues?.get(1)
            val removable = remRe.find(line)?.groupValues?.get(1)
            foundAny = true
            val kind = when {
                isEuicc == "true" && removable == "false" -> "【内置 eUICC —— 本项目目标】"
                isEuicc == "true" && removable == "true" -> "【可拆卸 eUICC —— 非本项目目标】"
                isEuicc == "false" -> "【普通实体 SIM】"
                else -> "【未知类型】"
            }
            log("cardId=$cid isEuicc=$isEuicc isRemovable=$removable -> $kind")
        }
        if (!foundAny) log("未解析出 mCardId 字段，字段名可能与预期不同，请人工核对上方原始行")
    }

    private fun probeSeHal(log: (String) -> Unit) {
        for (name in listOf("SIM1", "SIM2", "eSE1")) {
            val r = ShizukuShell.exec("service check android.hardware.secure_element.ISecureElement/$name")
            log("ISecureElement/$name -> $r")
        }
        log("说明: 高通平台 SIM1/SIM2 对应物理 SIM 槽的 SE HAL 实例；")
        log("      内置 eUICC 通常映射到其中一个槽位（由上方 cardId/isRemovable 区分）【理论可行，需实测 APDU 确认】")
    }

    private fun probeOmapi(ctx: Context, log: (String) -> Unit) {
        try {
            val latch = CountDownLatch(1)
            val se = SEService(ctx, { it.run() }, { latch.countDown() })
            if (!latch.await(6, TimeUnit.SECONDS)) {
                log("OMAPI SEService 连接超时")
                return
            }
            val readers = se.readers
            if (readers.isEmpty()) { log("OMAPI readers = 空"); return }
            for (r in readers) {
                val present = try { r.isSecureElementPresent } catch (t: Throwable) { "?(${t.javaClass.simpleName})" }
                log("OMAPI reader: ${r.name} isPresent=$present")
            }
            log("（遵循 Diagnostic 只读原则：未 openLogicalChannel，未发送任何 APDU）")
        } catch (t: Throwable) {
            log("OMAPI 异常: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun probeShellPerms(log: (String) -> Unit) {
        log("-- shell(uid 2000) 关键权限审计 --")
        log(ShizukuShell.exec("appops get shell | grep -iE \"EMBEDDED|PHONE_STATE\" || echo \"appops 查询无匹配\""))
        log(ShizukuShell.exec("pm list permissions | grep -iE \"WRITE_EMBEDDED_SUBSCRIPTIONS|MODIFY_PHONE_STATE\" || true"))
    }

    private fun probeMotoLpa(log: (String) -> Unit) {
        log("-- com.motorola.euiccmoto --")
        log(ShizukuShell.exec("pm path com.motorola.euiccmoto"))
        log(ShizukuShell.exec("dumpsys package com.motorola.euiccmoto | grep -E \"versionName|versionCode\" | head -n 4"))
        log("已知结论（此前源码级取证）:")
        log("  - MotoEuiccService.onDownloadSubscription / onGetDownloadableSubscriptionMetadata 均为 null 空实现【源码确认】")
        log("  - EuiccCardManager 以 shell 调用返回 -3 CALLER_NOT_ALLOWED【已经验证】")
        log("  - 本工具不重复发起调用（避免无谓的 binder 流量），也不做任何写操作")
    }
}
