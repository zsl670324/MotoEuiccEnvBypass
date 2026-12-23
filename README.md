# MotoEuiccEnvBypass

面向 Motorola / Lenovo `EuiccMoto`（`com.motorola.euiccmoto`）地区门的环境自动化与自检工具，配套只读诊断版 `MotoEuiccDiagnostic`。

> **重要声明：本工具不执行任何 eSIM Profile 下载、删除、启用或禁用操作**，只读取与系统相同的判定输入源、预测地区门结果，并通过 Shizuku 调整飞行模式 / 时区 / Wi-Fi / 权限等系统环境。仅供个人合法合规研究与调试使用，请遵守当地法规与运营商条款。

## 下载成品 APK

- [Releases 页面](https://github.com/zsl670324/MotoEuiccEnvBypass/releases/tag/v1.7)
- 主程序：[MotoEuiccEnvBypass.apk](https://github.com/zsl670324/MotoEuiccEnvBypass/releases/download/v1.7/MotoEuiccEnvBypass.apk)（包名 `com.motoeuicc.envbypass`，标签 `moto环境配置`，660,791 字节）
  - SHA-256：`6F47A0EF6A98FE7C00D1955DB326A09E0940CDB0B27D82E3977F59913E58B12D`
- 只读诊断版：[MotoEuiccDiagnostic.apk](https://github.com/zsl670324/MotoEuiccEnvBypass/releases/download/v1.7/MotoEuiccDiagnostic.apk)

两个 APK 也直接保存在仓库根目录与 `diagnostic/` 下，可直接下载或克隆获取。

## 背景

对 `EuiccMoto` 反编译后确认，其地区门（`x3/e.java`）的判定链大致为：

1. `TelephonyManager.getNetworkCountryIso()`
2. 若为空且 Moto 持有 `ACCESS_COARSE_LOCATION`，回退到 `WifiManager.getCountryCode()`
3. 若为空且时区为 `Asia/Shanghai` / `Asia/Chongqing`，视作 `"CN"`
4. 若仍为空，取默认订阅的 `getSimCountryIso()`
5. 空值默认按 `CN` 处理；判定为 `CN` 且目标 Profile 的 MCC 不在 `{460, 461}` 时拦截（`not_allow_row_esim`）

另外 `a4/n.java` 的 `exceeds_limit` 检查：已安装 eSIM Profile 数量 `>= 2` 时会拦截（停用不算，需要删除）。

本工具镜像上述输入源做自检预测，并提供一键环境配置。

## 功能（v1.7）

- **环境自检**：读取 `networkCountryIso`、时区、Moto 定位权限状态、`simCountryIso`、已安装 eSIM Profile 数量，输出与 Moto 一致的判定预测
- **一键配置**（经 Shizuku shell 身份执行）：开启飞行模式、打开 Wi-Fi、切换时区、回收 `com.motorola.euiccmoto` 的 `ACCESS_COARSE_LOCATION`
- **恢复环境**：还原配置前保存的飞行模式与时区
- **导出日志**：保存到应用外部文件目录并可调起分享
- **Shizuku 管理**：重启进程接收 Binder 推送、主动拉取 Binder（Manager Provider 通道）
- **打开下载 eSIM**：直达系统 `PROVISION_EMBEDDED_SUBSCRIPTION` 对话框
- Material 3 风格纯代码 UI，深浅色主题自适应

## 使用条件

- 已启用内置 eUICC 的 Motorola / Lenovo 机型（如 XT2611-1）
- 安装并启动 [Shizuku](https://github.com/RikkaApps/Shizuku)（v13+），对本 App 完成授权
- SIM1 卡槽插入**非大陆实体电话卡**（废卡也可以）
- 先关闭系统「自动确定日期与时间」和「自动设置时区」
- 建议按 `READ_PHONE_STATE` 权限授权，以便读取与 Moto 同源的国家码

## 用法

1. 先启动 Shizuku 服务，再打开本 App（服务晚于 App 启动时需重启 App 进程）
2. 确认顶部 Shizuku Binder 状态为「已连接」；否则可使用「主动拉取 Binder」或「重启进程收 Binder」
3. 点击「打开下载 eSIM」打开系统对话框（先不要提交）
4. 选择目标时区（默认 `Asia/Tokyo`，可下拉选择或手动输入 IANA 时区 ID），点击「一键配置」
5. 等待约 5 秒自动自检；结束使用后可点「恢复环境」

> 若日志提示 `已安装 eSIM Profile 总数 >= 2`，需要在「设置 → SIM 管理」中删除多余 Profile，停用无效。

## 诊断版

`diagnostic/` 内是只读版 `MotoEuiccDiagnostic`（包名 `com.motoeuicc.diagnostic`），仅通过 Shizuku 收集 eUICC / 系统状态并导出日志，不修改任何配置或 Profile。

## 构建

无需 Gradle，直接用 PowerShell 脚本调用 `kotlinc` + Android build-tools（aapt2 / d8 / zipalign / apksigner）：

- 需要 JDK 17、Kotlin 编译器、Android build-tools r37、`platform-35/android.jar`、`r8.jar` 以及 Shizuku 的 api / aidl / shared / provider jar
- `build.ps1` 复用同目录下 `toolchain/` 中的工具链（该目录和 `out/` 构建中间产物未纳入版本库）
- 运行 `powershell -ExecutionPolicy Bypass -File .\build.ps1` 生成 `MotoEuiccEnvBypass.apk`
- `diagnostic/build.ps1` 用于构建只读诊断版

## 目录结构

```
app/                        # 主程序源码（Kotlin + AndroidManifest + 资源）
  src/com/motoeuicc/envbypass/MainActivity.kt
  src/com/motoeuicc/envbypass/ShizukuShell.kt
diagnostic/                 # 只读诊断版源码与构建脚本
build.ps1                   # 主程序无 Gradle 构建脚本
MotoEuiccEnvBypass.apk      # 预编译 APK
README.md
```

## 已知问题

- 「重启进程收 Binder」使用 `AlarmManager.setExact()`；在 Android 12+ 若 App 没有 `SCHEDULE_EXACT_ALARM` / `USE_EXACT_ALARM` 权限，会抛出 `SecurityException`。变通办法：在系统设置中给本 App 开启「精确 alarms」权限，或直接从最近任务划掉后重新打开 App。
- `Shizuku` 服务必须在 App 进程启动前运行，否则 Binder 推送不到；可用「主动拉取 Binder」或在服务启动后重启 App。

## License

MIT
