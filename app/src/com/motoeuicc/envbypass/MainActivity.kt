package com.motoeuicc.envbypass

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku
import java.io.File
import java.util.TimeZone
import kotlin.concurrent.thread

/**
 * MotoEuiccEnvBypass —— 配合 Motorola EuiccMoto 地区门（x3.e.a）的环境自动化工具。
 *
 * 判定链镜像（源码确认，D:\euicc-src\EuiccMoto-src\sources\x3\e.java）:
 *   iso = getNetworkCountryIso()
 *   if (iso 为空 且 Moto 有 ACCESS_COARSE_LOCATION) iso = WifiManager.getCountryCode()
 *   if (iso 为空 且 时区 ∈ {Asia/Shanghai, Asia/Chongqing}) iso = "CN"
 *   if (iso 为空) iso = getSimCountryIso()            // 默认订阅
 *   isCN = iso 为空 ? TRUE : equalsIgnoreCase("CN")    // 空值默认 CN
 *   isCN 且 目标 profile MCC ∉ {460,461} → 拦截
 *
 * 本工具职责：读取与 Moto 完全相同的输入源并预测判定；一键配置环境（飞行模式/时区/Wi-Fi/回收定位权限）。
 * 不做任何 eSIM 数据操作（不下载/不删除/不启用禁用 Profile）。
 *
 * v1.7 UI：Material 3 风格卡片布局，深浅色主题自适应（values-night 令牌），纯代码构建，
 *          功能入口与执行逻辑与 v1.6 完全一致。
 */
class MainActivity : Activity() {

    private val logBuf = StringBuilder()
    private lateinit var logView: TextView
    private lateinit var scroll: ScrollView
    private lateinit var tzInput: AutoCompleteTextView
    private lateinit var verdictView: TextView
    private lateinit var statusDotBg: GradientDrawable
    private lateinit var statusPillBg: GradientDrawable
    private lateinit var statusText: TextView
    private lateinit var statusDetail: TextView
    private lateinit var pullCard: LinearLayout
    private lateinit var pullTitle: TextView

    /** 修改前原始状态，用于恢复 */
    private var savedAirplane: String? = null
    private var savedTz: String? = null

    companion object {
        private const val CN_TIMEZONES = "Asia/Shanghai|Asia/Chongqing"
        private const val MOTO_PKG = "com.motorola.euiccmoto"
        private const val LOC_PERM = "android.permission.ACCESS_COARSE_LOCATION"
        private val MP = LinearLayout.LayoutParams.MATCH_PARENT
        private val WC = LinearLayout.LayoutParams.WRAP_CONTENT

        /** 常用目标时区（下拉快捷选择，仅提供候选，不改变原有取值/校验流程） */
        private val COMMON_TIMEZONES = listOf(
            "Asia/Tokyo", "Asia/Seoul", "Asia/Hong_Kong", "Asia/Taipei",
            "Asia/Singapore", "Asia/Kuala_Lumpur", "Asia/Bangkok", "Asia/Jakarta",
            "Asia/Manila", "Asia/Dubai",
            "Europe/London", "Europe/Paris", "Europe/Berlin", "Europe/Madrid",
            "Europe/Rome", "Europe/Amsterdam", "Europe/Zurich", "Europe/Stockholm",
            "Europe/Moscow",
            "America/New_York", "America/Chicago", "America/Denver", "America/Los_Angeles",
            "America/Toronto", "America/Vancouver", "America/Mexico_City", "America/Sao_Paulo",
            "Australia/Sydney", "Australia/Melbourne", "Pacific/Auckland"
        )
    }

    // ---------- 视觉辅助（仅 UI，不触碰业务逻辑） ----------

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    /** 按当前深浅色主题解析颜色令牌 */
    private fun c(resId: Int): Int = resources.getColor(resId, theme)

    private fun cardBg(radius: Float): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(c(R.color.card_bg))
        setStroke(dp(1f), c(R.color.card_stroke))
    }

    private fun makeCard(pad: Float = 14f): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = cardBg(20f)
        setPadding(dp(pad), dp(11f), dp(pad), dp(11f))
    }

    /** 按压时轻微缩放的反馈动画（不拦截点击） */
    private fun pressFeedback(v: View) {
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN ->
                    view.animate().scaleX(0.97f).scaleY(0.97f).setDuration(80).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    view.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
            }
            false
        }
    }

    /** 点击后的短暂高亮脉冲（加载/已响应反馈，纯视觉） */
    private fun clickPulse(v: View) {
        v.animate().alpha(0.6f).setDuration(100).start()
        v.postDelayed({ v.animate().alpha(1f).setDuration(220).start() }, 480)
    }

    private fun sectionLabel(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 12.5f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(c(R.color.text_secondary))
    }

    private fun pill(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 11f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(c(R.color.accent))
        val g = GradientDrawable()
        g.cornerRadius = dp(10f).toFloat()
        g.setColor(c(R.color.accent_soft))
        background = g
        setPadding(dp(9f), dp(4f), dp(9f), dp(4f))
    }

    /** 带浅色圆角底框的功能图标 */
    private fun iconBox(iconRes: Int, box: Float = 36f): LinearLayout {
        val frame = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            val g = GradientDrawable()
            g.cornerRadius = dp(12f).toFloat()
            g.setColor(c(R.color.accent_soft))
            background = g
        }
        val iv = ImageView(this).apply {
            setImageResource(iconRes)
            setColorFilter(c(R.color.accent))
        }
        frame.addView(iv, LinearLayout.LayoutParams(dp(box * 0.5f), dp(box * 0.5f)))
        return frame
    }

    /** 2x2 功能卡片 */
    private fun featureCard(iconRes: Int, title: String, desc: String, op: () -> Unit): LinearLayout {
        val card = makeCard(12f)
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(iconBox(iconRes), LinearLayout.LayoutParams(dp(36f), dp(36f)))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply {
            text = title
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(c(R.color.text_primary))
        })
        col.addView(TextView(this).apply {
            text = desc
            textSize = 10.5f
            setTextColor(c(R.color.text_secondary))
            setLineSpacing(0f, 1.05f)
        }, LinearLayout.LayoutParams(WC, WC).apply { topMargin = dp(1f) })
        top.addView(col, LinearLayout.LayoutParams(0, WC, 1f).apply { marginStart = dp(10f) })
        card.addView(top)
        card.setOnClickListener { clickPulse(card); op() }
        pressFeedback(card)
        return card
    }

    /** 紧凑型色调按钮（Shizuku 管理操作） */
    private fun tonalButton(iconRes: Int, title: String, op: () -> Unit): LinearLayout {
        val b = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            orientation = LinearLayout.HORIZONTAL
            val g = GradientDrawable()
            g.cornerRadius = dp(14f).toFloat()
            g.setColor(c(R.color.tonal_bg))
            background = g
            setPadding(dp(8f), dp(10f), dp(8f), dp(10f))
        }
        val iv = ImageView(this).apply {
            setImageResource(iconRes)
            setColorFilter(c(R.color.accent))
        }
        b.addView(iv, LinearLayout.LayoutParams(dp(16f), dp(16f)))
        val tv = TextView(this).apply {
            text = title
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(c(R.color.accent))
        }
        b.addView(tv, LinearLayout.LayoutParams(WC, WC).apply { marginStart = dp(7f) })
        b.setOnClickListener { op() }
        pressFeedback(b)
        return b
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // 主界面固定一屏布局：除日志区外不滚动，日志区独占剩余高度、唯一滚动容器，
        // 从根源消除嵌套 ScrollView 的滑动冲突。
        val fixed = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(4f), dp(14f), dp(8f))
        }

        fun addSection(v: View, top: Int = 8) {
            fixed.addView(v, LinearLayout.LayoutParams(MP, WC).apply { topMargin = dp(top.toFloat()) })
        }

        // ===== 顶部标题区 =====
        val logo = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            val g = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(c(R.color.accent), c(R.color.accent_deep)))
            g.cornerRadius = dp(13f).toFloat()
            background = g
        }
        logo.addView(ImageView(this).apply { setImageResource(R.drawable.ic_launcher_foreground) },
            LinearLayout.LayoutParams(dp(28f), dp(28f)))
        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(this).apply {
            text = "MotoEuiccEnvBypass"
            textSize = 16.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(c(R.color.text_primary))
        })
        titleCol.addView(TextView(this).apply {
            text = "地区与系统环境配置 · 不做任何 eSIM 数据操作"
            textSize = 10.5f
            setTextColor(c(R.color.text_secondary))
        }, LinearLayout.LayoutParams(WC, WC).apply { topMargin = dp(2f) })
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(logo, LinearLayout.LayoutParams(dp(40f), dp(40f)))
        header.addView(titleCol, LinearLayout.LayoutParams(0, WC, 1f).apply { marginStart = dp(11f) })
        header.addView(pill("v1.7"))
        fixed.addView(header)

        // ===== 使用前必读（醒目提示卡） =====
        val hintCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val g = GradientDrawable()
            g.cornerRadius = dp(20f).toFloat()
            g.setColor(c(R.color.warn_soft))
            g.setStroke(dp(1f), c(R.color.warn))
            background = g
            setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
        }
        val hintTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        hintTop.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_warning)
            setColorFilter(c(R.color.warn))
        }, LinearLayout.LayoutParams(dp(20f), dp(20f)))
        hintTop.addView(TextView(this).apply {
            text = "使用前必读"
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(c(R.color.warn))
        }, LinearLayout.LayoutParams(WC, WC).apply { marginStart = dp(8f) })
        hintCard.addView(hintTop)
        hintCard.addView(TextView(this).apply {
            text = "① SIM1 卡槽必须插入非大陆电话卡（废卡/无效卡也可以）"
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(c(R.color.text_primary))
            setLineSpacing(0f, 1.15f)
        }, LinearLayout.LayoutParams(WC, WC).apply { topMargin = dp(8f) })
        hintCard.addView(TextView(this).apply {
            text = "② 先关闭系统「自动确定日期与时间」和「自动设置时区」，再点击下方操作"
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(c(R.color.text_primary))
            setLineSpacing(0f, 1.15f)
        }, LinearLayout.LayoutParams(WC, WC).apply { topMargin = dp(4f) })
        hintCard.addView(TextView(this).apply {
            text = "③ 先点下方「打开下载 eSIM」按钮打开对话框，再启动一键配置"
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(c(R.color.text_primary))
            setLineSpacing(0f, 1.15f)
        }, LinearLayout.LayoutParams(WC, WC).apply { topMargin = dp(4f) })
        fixed.addView(hintCard, LinearLayout.LayoutParams(MP, WC).apply { topMargin = dp(8f) })

        // ===== Shizuku Binder 状态卡片 =====
        val statusCard = makeCard()
        statusCard.addView(sectionLabel("SHIZUKU BINDER"))
        statusDotBg = GradientDrawable().apply { shape = GradientDrawable.OVAL }
        statusPillBg = GradientDrawable().apply { cornerRadius = dp(12f).toFloat() }
        statusText = TextView(this).apply {
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            background = statusPillBg
            setPadding(dp(12f), dp(3f), dp(12f), dp(3f))
        }
        val stRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        stRow.addView(View(this).apply { background = statusDotBg },
            LinearLayout.LayoutParams(dp(10f), dp(10f)))
        stRow.addView(statusText, LinearLayout.LayoutParams(WC, WC).apply { marginStart = dp(10f) })
        statusCard.addView(stRow, LinearLayout.LayoutParams(WC, WC).apply { topMargin = dp(8f) })
        statusDetail = TextView(this).apply {
            textSize = 11f
            setTextColor(c(R.color.text_secondary))
        }
        statusCard.addView(statusDetail, LinearLayout.LayoutParams(WC, WC).apply { topMargin = dp(4f) })
        addSection(statusCard)

        // ===== 目标环境配置卡片（时区输入） =====
        val envCard = makeCard()
        envCard.addView(sectionLabel("目标环境"))
        tzInput = AutoCompleteTextView(this).apply {
            setText("Asia/Tokyo")
            hint = "例如 Asia/Tokyo"
            inputType = InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(true)
            textSize = 15f
            setTextColor(c(R.color.text_primary))
            setHintTextColor(c(R.color.text_secondary))
            val b = GradientDrawable()
            b.cornerRadius = dp(14f).toFloat()
            b.setColor(c(R.color.input_bg))
            b.setStroke(dp(1f), c(R.color.card_stroke))
            background = b
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            // 常用时区下拉选择；选中项为纯时区 ID，也可继续手动输入任意 IANA 时区
            setAdapter(ArrayAdapter(this@MainActivity,
                android.R.layout.simple_dropdown_item_1line, COMMON_TIMEZONES))
            threshold = 0
            setOnClickListener { showDropDown() }
        }
        envCard.addView(tzInput, LinearLayout.LayoutParams(MP, WC).apply { topMargin = dp(8f) })
        addSection(envCard)

        // ===== 自检结论卡片 =====
        val verdictCard = makeCard()
        verdictCard.addView(sectionLabel("自检结论"))
        verdictView = TextView(this).apply {
            text = "等待自检"
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(c(R.color.text_secondary))
        }
        verdictCard.addView(verdictView, LinearLayout.LayoutParams(WC, WC).apply { topMargin = dp(6f) })
        addSection(verdictCard)

        // ===== 功能卡片 2x2 =====
        fun gridRow(a: View, b: View): LinearLayout {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(a, LinearLayout.LayoutParams(0, WC, 1f).apply { marginEnd = dp(6f) })
            row.addView(b, LinearLayout.LayoutParams(0, WC, 1f).apply { marginStart = dp(6f) })
            return row
        }
        val cardCheck = featureCard(R.drawable.ic_activity, "环境自检", "读取与 Moto 同源的判定输入并预测") { selfCheck() }
        val cardApply = featureCard(R.drawable.ic_settings, "一键配置", "飞行模式 · 时区 · Wi-Fi · 权限") { applyEnv() }
        val cardRestore = featureCard(R.drawable.ic_refresh, "恢复环境", "还原配置前保存的原始状态") { restoreEnv() }
        val cardExport = featureCard(R.drawable.ic_file_text, "导出日志", "保存并分享本次运行日志") { exportLog() }
        addSection(gridRow(cardCheck, cardApply))
        addSection(gridRow(cardRestore, cardExport))

        // ===== Shizuku 管理操作卡片 =====
        val mgmtCard = makeCard()
        mgmtCard.addView(sectionLabel("SHIZUKU 管理"))
        val restartBtn = tonalButton(R.drawable.ic_restart, "重启进程收 Binder") { restartProcess() }
        pullCard = tonalButton(R.drawable.ic_pull, "主动拉取 Binder") {
            pullCard.isEnabled = false
            pullCard.animate().alpha(0.6f).setDuration(120).start()
            pullTitle.text = "拉取中…"
            thread(name = "pull") {
                val r = ShizukuShell.pullBinder(this@MainActivity)
                log(r)
                runOnUiThread {
                    pullCard.isEnabled = true
                    pullCard.animate().alpha(1f).setDuration(180).start()
                    pullTitle.text = "主动拉取 Binder"
                    updateShizukuStatus()
                    toast(r.lines().first())
                }
            }
        }
        pullTitle = pullCard.getChildAt(1) as TextView
        mgmtCard.addView(gridRow(restartBtn, pullCard),
            LinearLayout.LayoutParams(MP, WC).apply { topMargin = dp(8f) })
        // 一键直达系统「下载新的 eSIM」对话框（Moto 新双卡设计入口，实测有效）
        val openEsimBtn = tonalButton(R.drawable.ic_sim_download, "打开下载 eSIM") { openEsimDownload() }
        mgmtCard.addView(openEsimBtn,
            LinearLayout.LayoutParams(MP, WC).apply { topMargin = dp(8f) })
        addSection(mgmtCard)

        // ===== 运行日志卡片（独占剩余空间，唯一滚动区） =====
        val logCard = makeCard()
        logCard.addView(sectionLabel("运行日志"))
        logView = TextView(this).apply {
            textSize = 12f
            setTextIsSelectable(true)
            setLineSpacing(0f, 1.15f)
            setTextColor(c(R.color.text_primary))
        }
        // 可选中文字的 TextView 会消费触摸事件导致内层 ScrollView 滚不动。
        // 自定义滚动容器：垂直位移超过 touchSlop 时无条件接管手势（点击/长按复制不受影响），
        // 并忽略子 view 的 requestDisallowInterceptTouchEvent 请求。
        scroll = object : ScrollView(this) {
            private var downY = 0f
            override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> downY = ev.y
                    MotionEvent.ACTION_MOVE ->
                        if (kotlin.math.abs(ev.y - downY) >
                            ViewConfiguration.get(context).scaledTouchSlop) return true
                }
                return super.onInterceptTouchEvent(ev)
            }
            override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
                // 日志区滚动优先，忽略子 view 的禁止拦截请求
            }
        }
        scroll.addView(logView)
        logCard.addView(scroll, LinearLayout.LayoutParams(MP, 0, 1f).apply { topMargin = dp(8f) })
        logCard.minimumHeight = dp(140f)

        root.addView(fixed, LinearLayout.LayoutParams(MP, WC))
        root.addView(logCard, LinearLayout.LayoutParams(MP, 0, 1f).apply { topMargin = dp(8f) })

        // 挖孔屏/状态栏/导航栏遮挡修复：targetSdk 35+ 强制 edge-to-edge，手动吃掉 insets
        root.setOnApplyWindowInsetsListener { v, insets ->
            val top = insets.systemWindowInsetTop
            val cutoutTop = if (Build.VERSION.SDK_INT >= 28) insets.displayCutout?.safeInsetTop ?: 0 else 0
            val cutoutBottom = if (Build.VERSION.SDK_INT >= 28) insets.displayCutout?.safeInsetBottom ?: 0 else 0
            val navBottom = insets.systemWindowInsetBottom
            v.setPadding(0, maxOf(top, cutoutTop) + dp(6f), 0, maxOf(navBottom, cutoutBottom) + dp(4f))
            insets.consumeSystemWindowInsets()
        }

        setContentView(root)

        log("== MotoEuiccEnvBypass v1.7 ==")
        // Shizuku server 在 App 进程启动时才推送 binder；服务晚于 App 启动时需要重启 App 进程
        Shizuku.addBinderReceivedListenerSticky {
            log("Shizuku binder 已连接 ✓ pingBinder=${ShizukuShell.available()}")
            log("现在可以：环境自检 / 一键配置")
            updateShizukuStatus()
        }
        log("Shizuku: pingBinder=${ShizukuShell.available()}")
        if (!ShizukuShell.available()) {
            log("server 推送未到，自动尝试主动拉取（v1.5 新通道）...")
            thread(name = "autopull") {
                val r = ShizukuShell.pullBinder(this)
                log(r)
                runOnUiThread { updateShizukuStatus() }
            }
            log("binder 尚未收到。排查顺序：")
            log("  1) 打开 Shizuku 应用，确认主页显示『运行中』(绿色)")
            log("  2) 服务运行中 → 点下方[重启进程收 Binder]按钮")
            log("     （效果等同强行停止+重开，但不用离开本 App）")
            log("  3) 正确顺序永远是：先启动 Shizuku 服务，再启动/重启本 App")
        }
        log("")
        updateShizukuStatus()
    }

    override fun onResume() {
        super.onResume()
        updateShizukuStatus()
    }

    /** 状态卡片实时刷新：连接指示灯 + pingBinder 文案（状态变化由 binder 回调/拉取完成触发） */
    private fun updateShizukuStatus() {
        val ok = ShizukuShell.available()
        statusDotBg.setColor(c(if (ok) R.color.dot_ok else R.color.dot_err))
        statusPillBg.setColor(c(if (ok) R.color.ok_soft else R.color.err_soft))
        statusText.text = if (ok) "已连接" else "未连接"
        statusText.setTextColor(c(if (ok) R.color.ok else R.color.err))
        statusDetail.text = if (ok)
            "pingBinder=true · 可以执行环境自检与一键配置"
        else
            "pingBinder=false · 服务推送未到，可重启进程或手动拉取"
    }

    private fun log(line: String) {
        runOnUiThread {
            // 仅在已处于底部时自动跟随滚动；上滑查看历史日志时不强制拉回底部
            val follow = !scroll.canScrollVertically(1)
            logBuf.appendLine(line)
            refreshLogView()
            if (follow) scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    /** 按行语义配色：拦截=红，放行/成功=绿，注意/操作指引=橙，节标题=蓝（深浅主题自适应） */
    private fun lineColor(line: String): Int? = when {
        line.contains("拦截") || line.contains("✗") -> c(R.color.err)
        line.contains("放行") || line.contains("✓") || line.contains("已连接") || line.contains("配置完成") -> c(R.color.ok)
        line.contains("不可预测") || line.contains("需修改") || line.contains("有风险") ||
            line.contains("空值默认 CN") || line.contains("请") || line.contains("←") -> c(R.color.warn)
        line.startsWith("==") || line.startsWith(">>>") -> c(R.color.info)
        else -> null
    }

    private fun refreshLogView() {
        val sb = SpannableStringBuilder()
        for (line in logBuf.lines()) {
            val start = sb.length
            sb.append(line).append("\n")
            val c = lineColor(line)
            if (c != null) {
                sb.setSpan(ForegroundColorSpan(c), start, sb.length - 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        logView.text = sb
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    // ---------- 环境自检（判定输入全部与 Moto 同源） ----------

    private fun selfCheck() {
        log(">>> 环境自检 ${java.text.SimpleDateFormat("HH:mm:ss").format(java.util.Date())} <<<")

        // Moto 第1源/第4源需要 READ_PHONE_STATE（app 层运行时权限即可，值与 Moto 读到的一致）
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE)
                != PackageManager.PERMISSION_GRANTED) {
            log("需要 READ_PHONE_STATE 用于读取国家码（与 Moto 同源），请授权")
            requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), 10)
            return
        }

        val tm = getSystemService(TelephonyManager::class.java)
        val networkIso = try { tm?.networkCountryIso?.trim() ?: "" } catch (t: Throwable) { "[读取失败]" }
        val tzId = TimeZone.getDefault().getID()
        val simIso = try { tm?.simCountryIso?.trim() ?: "" } catch (t: Throwable) { "[读取失败]" }

        log("第1源 networkCountryIso = '${networkIso}'" + (if (networkIso.isEmpty()) "  (空 → 开飞行模式后正常)" else ""))
        log("时区 = $tzId" + (if (CN_TIMEZONES.split("|").contains(tzId)) "  ← 命中 CN 规则，需修改" else "  (非沪渝 → 跳过第3源)"))

        // Moto 第2源分支是否可能触发
        val motoLocGranted = checkMotoLocationPerm()
        log("Moto ACCESS_COARSE_LOCATION = " + when (motoLocGranted) {
            "granted" -> "已授予 ← 有风险(Wi-Fi 分支可触发)，建议一键配置回收"
            "denied"  -> "未授予  (正常，第2源跳过)"
            else      -> "未知(Shizuku 不可用)——默认状态应为未授予"
        })

        log("第4源 simCountryIso(默认订阅) = '${simIso}'" + (if (simIso.isEmpty()) "  (空 → 空值默认 CN!)" else ""))
        if (simIso.equals("cn", true)) {
            log("  ↑ 默认订阅是 CN SIM。请到 设置→SIM 管理：把默认上网卡切到境外实体卡，")
            log("    或临时关闭内置 eSIM(联通) 的卡开关（关闭是可逆操作，不删除 Profile）")
        }

        // Moto exceeds_limit 检查镜像（a4/n.java）：isEmbedded 的 Profile 总数 >= 2 → 拦截
        log("-- Profile 数量检查（a4/n.a 镜像）--")
        val sm = getSystemService(SubscriptionManager::class.java)
        val subs: List<SubscriptionInfo> = try {
            sm?.allSubscriptionInfoList?.filterNotNull() ?: emptyList()
        } catch (t: Throwable) {
            log("订阅列表读取失败: ${t.javaClass.simpleName}: ${t.message}")
            emptyList()
        }
        val embeddedCount = subs.count { it.isEmbedded }
        val countLine = "已安装 eSIM Profile 总数 = $embeddedCount" +
            (if (embeddedCount >= 2) "  ← ≥2 将被 exceeds_limit 拦截（含已停用的，必须删除）" else "  (<2 ✓)")
        log(countLine)
        for (s in subs) {
            val kind = if (s.isEmbedded) "eSIM Profile" else "实体卡"
            log("  - ${s.displayName} [$kind]")
        }
        if (embeddedCount >= 2) {
            log("  ↑ 解决：设置→SIM 管理 里删除多余的 eSIM Profile（停用无效，必须删除）")
            log("    注意：用于过地区门的境外卡若本身是可拆卸 eUICC，其 Profile 也计入数量 →")
            log("    需改用普通境外实体 SIM 过地区门（推荐），或删除其上 Profile")
        }

        // 镜像 x3.e.a 判定（假设第2源跳过：Moto 无定位权限）
        val finalIso = when {
            networkIso.isNotEmpty() -> networkIso
            motoLocGranted == "granted" -> "[不可预测：networkIso 空 且 Moto 有定位权限 → Wi-Fi 国家码分支]"
            CN_TIMEZONES.split("|").contains(tzId) -> "CN"
            else -> simIso
        }
        val isCN = if (finalIso.isEmpty()) true else finalIso.equals("CN", true)
        log("最终 iso = '$finalIso'")
        val verdict = when {
            finalIso.startsWith("[不可预测") -> "无法预测（先回收 Moto 定位权限再自检）"
            isCN -> "拦截 ✗  (判定 CN → not_allow_row_esim)"
            else -> "放行 ✓  (判定 ${finalIso.uppercase()} 非 CN → 可进入真实下载)"
        }
        log("目标 profile MCC ∉ {460,461} 时，预计判定: $verdict")
        verdictView.text = verdict
        verdictView.setTextColor(when {
            finalIso.startsWith("[不可预测") -> c(R.color.warn)
            isCN -> c(R.color.err)
            else -> c(R.color.ok)
        })
        log("")
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 10 && grantResults.isNotEmpty() &&
            grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            selfCheck()
        } else {
            log("READ_PHONE_STATE 被拒绝 → 无法读取判定输入源")
        }
    }

    private fun checkMotoLocationPerm(): String {
        if (!ShizukuShell.available()) return "unknown"
        val r = ShizukuShell.exec("dumpsys package $MOTO_PKG | grep -B1 'ACCESS_COARSE_LOCATION' | grep granted=")
        return when {
            r.contains("granted=true") -> "granted"
            r.contains("granted=false") -> "denied"
            else -> "unknown"
        }
    }

    // ---------- 一键配置（经 Shizuku，shell 身份） ----------

    private fun applyEnv() {
        if (!ShizukuShell.available()) {
            log("Shizuku binder 不可用。两种原因：")
            log("  1) 服务未启动 → 打开 Shizuku 应用启动服务")
            log("  2) 服务晚于本 App 启动 → 最近任务划掉本 App 后重新打开（进程重启才会收到 binder 推送）")
            toast("Shizuku 不可用，详见日志")
            ShizukuShell.requestPermission()
            return
        }
        if (ShizukuShell.permission() != 0) { toast("请先完成 Shizuku 授权"); ShizukuShell.requestPermission(); return }

        val targetTz = tzInput.text.toString().trim()
        if (targetTz.isEmpty() || CN_TIMEZONES.split("|").contains(targetTz)) {
            toast("目标时区不能为空且不能是 Asia/Shanghai / Asia/Chongqing"); return
        }

        thread(name = "apply") {
            log(">>> 一键配置开始 <<<")

            // 1. 保存原始状态
            savedAirplane = ShizukuShell.exec("settings get global airplane_mode_on").trim()
            savedTz = TimeZone.getDefault().getID()
            log("保存原始状态: airplane_mode_on=$savedAirplane, timezone=$savedTz")

            // 2. 飞行模式 ON（第1源清空）
            log("[飞行模式] ${ShizukuShell.exec("cmd connectivity airplane-mode enable")}")
            val state = ShizukuShell.exec("settings get global airplane_mode_on").trim()
            if (state != "1") {
                log("[飞行模式] cmd 未生效，尝试 settings+broadcast 兜底")
                log(ShizukuShell.exec("settings put global airplane_mode_on 1"))
                log(ShizukuShell.exec("am broadcast -a android.intent.action.AIRPLANE_MODE --ez state true"))
            }
            // 3. Wi-Fi 打开（下载链路需要网络，飞行模式不影响 Wi-Fi）
            log("[Wi-Fi] ${ShizukuShell.exec("svc wifi enable")}")

            // 4. 时区改到目标（第3源跳过）
            log("[时区-> $targetTz] ${ShizukuShell.exec("cmd alarm set-timezone $targetTz")}")
            val nowTz = ShizukuShell.exec("getprop persist.sys.timezone").trim()
            if (nowTz != targetTz) {
                log("[时区] cmd alarm 未能生效（当前 $nowTz），请手动: 设置→系统→日期和时间→时区")
            }

            // 5. 回收 Moto 定位权限（封死第2源 Wi-Fi 分支）
            log("[回收定位权限] ${ShizukuShell.exec("pm revoke $MOTO_PKG $LOC_PERM")}")

            log(">>> 配置完成，等待 5 秒让飞行模式生效后自动自检 <<<")
            Thread.sleep(5000)
            // 自检会更新 UI（结论卡片），调度到主线程执行，避免跨线程更新视图
            runOnUiThread { selfCheck() }
        }
    }

    // ---------- 恢复环境 ----------

    private fun restoreEnv() {
        if (!ShizukuShell.available()) { toast("Shizuku 不可用"); return }
        thread(name = "restore") {
            log(">>> 恢复环境 <<<")
            if (savedAirplane != null) {
                log("[飞行模式 OFF] ${ShizukuShell.exec("cmd connectivity airplane-mode disable")}")
            }
            if (savedTz != null) {
                log("[时区恢复 $savedTz] ${ShizukuShell.exec("cmd alarm set-timezone $savedTz")}")
            }
            log("说明: 定位权限保持回收状态（Moto 原始状态本就无定位权限）；Wi-Fi 不自动关闭；")
            log("      默认 SIM 卡设置不会自动改回，请按需在 设置→SIM 管理 手动调整")
            log(">>> 完成 <<<")
        }
    }

    // ---------- 进程自重启（接收 Shizuku binder 推送） ----------

    /**
     * Shizuku server 只在 App 进程启动时推送 binder。若服务晚于 App 启动，
     * 必须重启进程。本方法用 ProcessPhoenix 机制：挂 100ms 闹钟 → 杀掉自己 →
     * 系统因待启动的 Activity 拉起新进程 → ShizukuProvider 重新 attach → server 推送 binder。
     * 前提：Shizuku 服务此刻必须处于运行中。
     */
    /** 通过 Shizuku shell 直接调起系统「下载新的 eSIM」对话框（Moto 新双卡设计入口，已逆向实测） */
    private fun openEsimDownload() {
        if (!ShizukuShell.available()) {
            toast("Shizuku 未连接，无法打开")
            return
        }
        log(">>> 打开系统「下载新的 eSIM」对话框… <<<")
        thread(name = "openesim") {
            val r = ShizukuShell.exec(
                "am start -a android.telephony.euicc.action.PROVISION_EMBEDDED_SUBSCRIPTION " +
                    "-p com.android.phone --ez android.telephony.euicc.extra.FORCE_PROVISION true"
            )
            log(r)
            runOnUiThread {
                if (r.contains("Starting")) {
                    toast("已打开「下载新的 eSIM」对话框")
                } else {
                    toast("打开失败：${r.lines().firstOrNull() ?: r}")
                }
            }
        }
    }

    private fun restartProcess() {
        log(">>> 正在重启进程以接收 Shizuku binder 推送… <<<")
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val pi = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val am = getSystemService(AlarmManager::class.java)
        am?.setExact(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + 100, pi)
        Process.killProcess(Process.myPid())
        Runtime.getRuntime().exit(0)
    }

    // ---------- 导出 ----------

    private fun exportLog() {
        val f = File(getExternalFilesDir("logs"), "envbypass_${System.currentTimeMillis()}.log")
        f.writeText(logBuf.toString())
        toast("已导出: ${f.absolutePath}")
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, logBuf.toString())
        }
        try { startActivity(Intent.createChooser(i, "分享日志")) } catch (_: Throwable) {}
    }
}
